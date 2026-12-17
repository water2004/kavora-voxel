package dev.voxel.world;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.util.Util;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.lighting.LayerLightEventListener;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.BitSet;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/**
 * Client-thread snapshot of the 8×4×8 sections around the camera. Each physical page holds
 * 4096 uvec2 cells in XZY order, addressed by absolute coordinates modulo the volume size.
 * Word 0 carries type (high byte), biome medium (bits 17..23), sheets (16), area (15) and palette index.
 * Word 1 is 0xSEBBGGRR sky, emission and local light.
 * Type zero denotes unknown data, distinct from loaded air.
 */
public final class VoxelWorld {
    public static final int PAGE_BYTES = 4096 * 8;
    static final int CELL_BYTES = 256 * PAGE_BYTES;
    public static final int BYTES = CELL_BYTES + OpticalPalette.BYTES + EmitterGrid.BYTES + RainColumns.BYTES + LavaSurfaces.BYTES + LightBricks.BYTES;

    public interface Tracked {
        void voxel$watch(VoxelWorld observer);
    }

    // Same clock as Sodium's LevelSlice capture, before the worker runs.
    private record Change(long time, int index, BlockState before) {}

    private static final class Page {
        SectionPos pos;
        LevelChunk chunk;
        DataLayer sky;
        final ArrayDeque<Change> pending = new ArrayDeque<>();
        boolean meshChanged;
        long hiddenEdit = Long.MIN_VALUE;

        // An accepted build may predate more recent changes. In that case
        // replay just the outstanding edits backwards on a private copy.
        LevelChunkSection presented(LevelChunkSection live) {
            if (pending.isEmpty() || live == null) return live;
            var snapshot = live.copy();
            for (var it = pending.descendingIterator(); it.hasNext();) {
                var change = it.next();
                int i = change.index;
                snapshot.setBlockState(i & 15, i >> 8, i >> 4 & 15, change.before);
            }
            return snapshot;
        }
    }

    private final Page[] pages = new Page[256];
    private final BitSet edits = new BitSet(256);
    private final BitSet waiting = new BitSet(256);
    private final BitSet reload = new BitSet(256);
    private final BitSet resampleSky = new BitSet(256);
    private final BitSet dirty = new BitSet(256);
    private final int[] cells = new int[CELL_BYTES / 4];
    private final RainColumns rain = new RainColumns();
    private final EmitterGrid emitters = new EmitterGrid(cells);
    private final BlockOptics optics = new BlockOptics();
    private final LightBricks bricks = new LightBricks(optics);
    private final LocalLight light = new LocalLight(cells, dirty, optics.palette);
    private final ByteBuffer uploadBytes = ByteBuffer.allocateDirect(CELL_BYTES).order(ByteOrder.nativeOrder());
    private final IntBuffer uploadWords = uploadBytes.asIntBuffer();
    private final int[] climate = new int[64];
    private final int[] skyRow = new int[256];
    private final BlockPos.MutableBlockPos sample = new BlockPos.MutableBlockPos();
    private final DistantTerrain distant;
    private ClientLevel level;
    private int minX, minY, minZ;
    // Indexed like the 8 x 4 x 8 toroidal section array. A torch update
    // invalidates local lighting, not the silhouette of a distant skyline.
    private final int[] editedPages = new int[256 / Integer.SIZE];
    private boolean edited;
    private boolean bricksChanged;

    public VoxelWorld(DistantTerrain distant) {
        this.distant = distant;
        Arrays.setAll(pages, i -> new Page());
    }

    public boolean currentModels() {
        return optics.palette.models == Minecraft.getInstance().getModelManager().getBlockStateModelSet();
    }

    public ByteBuffer collectLights(HeldLights lights, net.minecraft.client.renderer.GameRenderer renderer) {
        return lights.collect(renderer, this, optics);
    }

    BlockOptics distantOptics() { return optics; }

    /** Both resident voxels and observed terrain can append model entries. */
    public void uploadPalette(BiConsumer<Integer, ByteBuffer> upload) {
        optics.palette.flush(upload);
    }

    public int minX() { return minX; }
    public int minY() { return minY; }
    public int minZ() { return minZ; }
    public boolean edited() { return edited; }

    public void writeEditMask(ByteBuffer target) {
        for (int bits : editedPages) target.putInt(bits);
    }

    private static int slot(int x, int y, int z) {
        return (x & 7) | (z & 7) << 3 | (y & 3) << 6;
    }

    private int page(int x, int y, int z) {
        if ((x - (minX >> 4) & ~7) != 0 || (z - (minZ >> 4) & ~7) != 0 || (y - (minY >> 4) & ~3) != 0) {
            return -1;
        }
        return slot(x, y, z);
    }

    public boolean bricksChanged() { return bricksChanged; }
    public boolean bricksReady() { return bricks.ready() && waiting.isEmpty(); }

    public void blockChanged(BlockPos pos, BlockState oldState, BlockState state) {
        int x = pos.getX() >> 4, y = pos.getY() >> 4, z = pos.getZ() >> 4;
        if (distant != null) distant.blockChanged(pos);
        rain.invalidate(x, z);
        int p = page(x, y, z);
        if (p < 0) {
            // Local pages publish their own bricks when the corresponding
            // geometry is presented. Only distant edits need a separate scan.
            if (oldState.getLightEmission() > 0 || state.getLightEmission() > 0 || level.dimension() == Level.NETHER)
                bricks.edit(x, y, z);
        } else if (Minecraft.getInstance().getModelManager().requiresRender(oldState, state)) {
            pages[p].pending.addLast(new Change(Util.getNanos(), cellIndex(pos), oldState));
            waiting.set(p);
        } else {
            edits.set(p);
        }
    }

    private static int cellIndex(BlockPos pos) {
        return (pos.getX() & 15) | (pos.getZ() & 15) << 4 | (pos.getY() & 15) << 8;
    }

    public BlockState presentedState(BlockPos pos) {
        int p = page(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
        if (p >= 0 && waiting.get(p)) {
            int index = cellIndex(pos);
            for (var change : pages[p].pending)
                if (change.index == index) return change.before;
        }
        return level.getBlockState(pos);
    }

    public boolean awaitingMeshes() { return !waiting.isEmpty(); }

    public void meshUploaded(int x, int y, int z, long captured) {
        int p = page(x, y, z);
        if (p < 0) return;
        var page = pages[p];
        boolean visibleEdit = waiting.get(p) && captured >= page.pending.getFirst().time;
        if (!visibleEdit && page.hiddenEdit == Long.MIN_VALUE) return;
        if (captured >= page.hiddenEdit) page.hiddenEdit = Long.MIN_VALUE;
        while (!page.pending.isEmpty() && page.pending.getFirst().time <= captured) page.pending.removeFirst();
        if (page.pending.isEmpty()) waiting.clear(p);
        page.meshChanged = true;
        edits.set(p);
    }

    public void releaseHidden(Predicate<SectionPos> visible) {
        for (int p = waiting.nextSetBit(0); p >= 0; p = waiting.nextSetBit(p + 1)) {
            if (visible.test(pages[p].pos)) continue;
            // The voxel update can proceed offscreen. Invalidate again if
            // a delayed mesh arrives after the camera has turned back.
            pages[p].hiddenEdit = pages[p].pending.getLast().time;
            pages[p].pending.clear();
            waiting.clear(p);
            edits.set(p);
        }
    }

    public void chunkUnloaded(ChunkPos pos) {
        bricks.chunk(pos.x(),pos.z(),false);
    }

    public void chunkLoaded(ChunkPos pos) {
        bricks.chunk(pos.x(),pos.z(),true);
        if (distant != null) distant.chunkLoaded(pos);
        rain.invalidate(pos.x(), pos.z());
        // The client can apply an entire packet to an existing chunk object in place.
        for (int y = minY >> 4; y < (minY >> 4) + 4; y++) {
            int p = page(pos.x(), y, pos.z());
            if (p >= 0) reload.set(p);
        }
    }

    public void skyChanged(int x, int y, int z) {
        // Sections without their own data layer inherit skylight from above.
        for (int sy = minY >> 4; sy <= y && sy < (minY >> 4) + 4; sy++) {
            int p = page(x, sy, z);
            if (p >= 0) resampleSky.set(p);
        }
    }

    private static int origin(int camera, int current, int radius) {
        // Hysteresis keeps bobbing and small reversals from repeatedly replacing a whole plane.
        return Math.abs(camera - current - radius) <= 9 ? current : (camera + 8 & ~15) - radius;
    }

    /** The upload callback must consume the direct buffer before returning. Offsets are bytes. */
    public void update(ClientLevel level, int camX, int camY, int camZ, boolean raining,
                       BiConsumer<Integer, ByteBuffer> upload) {
        if (this.level != level) {
            if (this.level != null) ((Tracked) this.level).voxel$watch(null);
            this.level = level;
            ((Tracked) level).voxel$watch(this);
            reload.set(0, 256);
            edits.clear();
        }
        int oldX = minX, oldY = minY, oldZ = minZ;
        minX = origin(camX, minX, 64);
        minY = origin(camY, minY, 32);
        minZ = origin(camZ, minZ, 64);
        bricks.move(minX,minY,minZ);
        var sky = level.getLightEngine().getLayerListener(LightLayer.SKY);
        edited = false;
        Arrays.fill(editedPages, 0);
        for (int x = minX >> 4; x < (minX >> 4) + 8; x++) {
            for (int z = minZ >> 4; z < (minZ >> 4) + 8; z++) {
                LevelChunk chunk = level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
                rain.update(level, x, z, chunk, raining);
                for (int y = minY >> 4; y < (minY >> 4) + 4; y++) {
                    int p = slot(x, y, z);
                    Page page = pages[p];
                    if (page.pos == null || page.pos.x() != x || page.pos.y() != y || page.pos.z() != z) {
                        if (page.pos != null && (edits.get(p) || waiting.get(p)))
                            bricks.edit(page.pos.x(), page.pos.y(), page.pos.z());
                        page.pos = SectionPos.of(x, y, z);
                        reload.set(p);
                    }
                    if (page.chunk != chunk) {
                        page.chunk = chunk;
                        reload.set(p);
                    }
                    if (reload.get(p)) {
                        page.pending.clear();
                        page.hiddenEdit = Long.MIN_VALUE;
                        page.meshChanged = false;
                        waiting.clear(p);
                    }
                    DataLayer skyLayer = chunk == null ? null : sky.getDataLayerData(page.pos);
                    if (reload.get(p) || edits.get(p) || page.sky != skyLayer || resampleSky.get(p)) {
                        page.sky = skyLayer;
                        if (capture(p, page, sky) || page.meshChanged) {
                            page.meshChanged = false;
                            editedPages[p >>> 5] |= 1 << (p & 31);
                            edited = true;
                        }
                        if (reload.get(p) || edits.get(p)) {
                            emitters.capture(p, chunk == null, upload);
                            bricks.local(x,y,z,chunk == null ? null : climate,level.dimension() == Level.NETHER);
                        }
                    }
                }
            }
        }
        if (!reload.isEmpty()) {
            for (int p = 0; p < pages.length; p++) {
                SectionPos pos = pages[p].pos;
                int x = pos.x(), y = pos.y(), z = pos.z();
                light.link(p, page(x - 1, y, z), page(x + 1, y, z), page(x, y, z - 1),
                        page(x, y, z + 1), page(x, y - 1, z), page(x, y + 1, z));
            }
            light.relink(reload);
        }
        reload.clear();
        edits.clear();
        resampleSky.clear();
        light.propagate(65_536);
        for (int p = dirty.nextSetBit(0); p >= 0;) {
            int end = dirty.nextClearBit(p);
            int size = (end - p) * PAGE_BYTES;
            uploadWords.clear().put(cells, p * PAGE_BYTES / 4, size / 4);
            upload.accept(p * PAGE_BYTES, uploadBytes.clear().limit(size));
            p = dirty.nextSetBit(end);
        }
        dirty.clear();
        bricksChanged = bricks.flush(level,upload) || minX!=oldX || minY!=oldY || minZ!=oldZ;
        if (raining) rain.flush(upload);
        emitters.flush(minX, minY, minZ, minX != oldX || minY != oldY || minZ != oldZ, upload);
    }

    // Artistic condensation potential. Biome tags also cover modded worlds
    // that participate in the corresponding vanilla climate families.
    private static int mistAffinity(Holder<Biome> biome) {
        if (!biome.value().hasPrecipitation()) return 12;
        if (biome.is(Biomes.SWAMP) || biome.is(Biomes.MANGROVE_SWAMP)) return 255;
        if (biome.is(BiomeTags.IS_JUNGLE) || biome.is(Biomes.LUSH_CAVES)) return 233;
        if (biome.is(BiomeTags.IS_RIVER)) return 185;
        if (biome.is(BiomeTags.IS_FOREST) || biome.is(BiomeTags.IS_TAIGA)) return 174;
        if (biome.is(BiomeTags.IS_OCEAN)) return 94;
        return 109;
    }

    // The same quart lattice stores aerosol composition below the roof.
    // Each biome is a category. Blend physical coefficients on the GPU.
    static int volcanicBiome(Holder<Biome> biome) {
        if (biome.is(Biomes.SOUL_SAND_VALLEY)) return 1;
        if (biome.is(Biomes.CRIMSON_FOREST)) return 2;
        if (biome.is(Biomes.WARPED_FOREST)) return 3;
        if (biome.is(Biomes.BASALT_DELTAS)) return 4;
        return 0;
    }

    private boolean capture(int p, Page page, LayerLightEventListener sky) {
        boolean reset = reload.get(p);
        int start = p * 4096;
        if (reset) {
            light.resetPage(p);
            dirty.set(p);
        }
        if (page.chunk == null) {
            Arrays.fill(cells, start * 2, (start + 4096) * 2, 0);
            return false;
        }
        int sectionIndex = level.getSectionIndexFromSectionY(page.pos.y());
        LevelChunkSection section = sectionIndex >= 0 && sectionIndex < level.getSectionsCount()
                ? page.chunk.getSection(sectionIndex) : null;
        boolean geometry = reset || edits.get(p);
        if (geometry) section = page.presented(section);
        boolean empty = section == null || section.hasOnlyAir();
        if (geometry) {
            bricks.beginPage();
            boolean volcanic = level.dimension() == Level.NETHER;
            if (section == null) Arrays.fill(climate, volcanic ? 0 : 54 << 17);
            else for (int i = 0; i < 64; i++) {
                var biome = section.getNoiseBiome(i & 3, i >> 4, i >> 2 & 3);
                int medium = volcanic ? volcanicBiome(biome) : mistAffinity(biome) >> 1;
                climate[i] = medium << 17;
            }
        }
        boolean changed = false;
        if (page.sky == null) {
            for (int i = 0; i < 256; i++) {
                sample.set(page.pos.minBlockX() + (i & 15), page.pos.minBlockY(), page.pos.minBlockZ() + (i >> 4));
                skyRow[i] = sky.getLightValue(sample);
            }
        }
        for (int j = 0; j < 4096; j++) {
            int i = start + j;
            int x = j & 15, y = j >> 8, z = (j >> 4) & 15;
            int current = cells[2 * i + 1];
            int skyValue = page.sky == null ? skyRow[j & 255] : page.sky.get(x, y, z);
            int packed = (current & 0x0fffffff) | skyValue << 28;
            if (geometry) {
                var state = empty ? null : section.getBlockState(x, y, z);
                int material = empty ? BlockOptics.AIR << 24 : optics.material(state);
                material |= climate[(x >> 2) | (z & 12) | (y & 12) << 2];
                int emission = empty ? 0 : optics.palette.emission(material,state);
                if (emission != 0) bricks.source(j,emission,material & 32767,(material & BlockOptics.AREA) != 0);
                packed = skyValue << 28 | emission << 24 | (reset ? 0 : current & 0xffffff);
                if (reset || material != cells[2 * i] || (current >>> 24 & 15) != emission) {
                    cells[2 * i] = material;
                    if (!reset || emission != 0) light.schedule(i);
                    changed = true;
                }
            }
            if (current != packed) {
                cells[2 * i + 1] = packed;
                changed = true;
            }
        }
        if (geometry && level.dimension()==Level.NETHER) bricks.occluders(section);
        if (changed) dirty.set(p);
        return changed && edits.get(p) && !reset;
    }
}
