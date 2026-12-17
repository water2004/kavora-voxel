package dev.voxel.world;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.BitSet;
import java.util.function.BiConsumer;

/**
 * Four-metre emitter and aerosol summaries in a 512 × 256 × 512 m window.
 * A section contains 64 summaries plus point and area occupancy masks.
 * Each representative references the live palette without copying block states.
 * Vertical neighbours are contiguous so a chunk replacement is one upload.
 */
final class LightBricks {
    private static final int COUNT = 32 * 32 * 16;
    private static final int POINT = 1 << 4; // after four bits of emission
    private static final int CELLS = 64, STRIDE = CELLS + 4;
    private static final int BYTES_PER_PAGE = STRIDE * 4;
    static final int BYTES = COUNT * BYTES_PER_PAGE;
    private static final byte[] EMPTY = new byte[BYTES_PER_PAGE];
    private final BlockCatalog catalog;
    private final ByteBuffer data = ByteBuffer.allocateDirect(BYTES).order(ByteOrder.nativeOrder());
    private final IntBuffer words = data.asIntBuffer();
    private final int[] result = new int[STRIDE], priority = new int[CELLS];
    private final BitSet occupied = new BitSet(COUNT), dirty = new BitSet(COUNT);
    private final BitSet pending = new BitSet(COUNT), edits = new BitSet(COUNT);
    // Sum the local coordinates of sources of the representative material.
    // Even a full brick fits in three bytes (64 * 3 < 256).
    private final int[] sums = new int[CELLS];
    private long molten;
    private int minX, minY, minZ, cursor;
    private boolean first = true;

    LightBricks(BlockCatalog catalog) {
        this.catalog = catalog;
    }

    private static int slot(int x, int y, int z) {
        return (y & 15) | (x & 31) << 4 | (z & 31) << 9;
    }

    private boolean contains(int x, int z) {
        return ((x-minX | z-minZ) & ~31) == 0;
    }

    void edit(int x, int y, int z) {
        if (contains(x,z) && (y-minY & ~15) == 0) edits.set(slot(x,y,z));
    }

    void chunk(int x, int z, boolean loaded) {
        if (!contains(x,z)) return;
        int base = slot(x,0,z);
        pending.set(base,base+16,loaded);
        if (!loaded) {
            edits.clear(base,base+16);
            for (int p=base; p<base+16; p++) clear(p);
        }
    }

    boolean ready() {
        return pending.isEmpty() && edits.isEmpty();
    }

    private void clear(int p) {
        if (!occupied.get(p)) return;
        data.slice(p * BYTES_PER_PAGE, BYTES_PER_PAGE).put(EMPTY);
        occupied.clear(p);
        dirty.set(p);
    }

    // Match the fine window's hysteresis. Retire departing tags immediately,
    // even if the replacing section cannot be reduced until a later frame.
    void move(int x, int y, int z) {
        int a = x-16, b = y-8, c = z-16;
        if (!first && minX == a && minY == b && minZ == c) return;
        for (int cz=c; cz<c+32; cz++) {
            for (int cx=a; cx<a+32; cx++) {
                boolean sameColumn = !first && contains(cx,cz);
                if (sameColumn && b == minY) continue;
                for (int cy=b; cy<b+16; cy++) {
                    if (sameColumn && (cy-minY & ~15) == 0) continue;
                    int p = slot(cx,cy,cz);
                    clear(p);
                    pending.set(p);
                    edits.clear(p);
                }
            }
        }
        minX = a;
        minY = b;
        minZ = c;
    }

    // Slot, XZY subcell, population minus one, biome code and lava bit.
    // A small lamp must remain identifiable next to a broad lava sheet.
    // Ties retain the first source in the section's native scan order.
    void source(int j, int intensity, int id, boolean lava) {
        if (id == 0) return;
        int i = (j >> 2 & 3) | (j >> 4 & 12) | (j >> 6 & 48);
        int loc = (j & 3) | (j >> 2 & 12) | (j >> 4 & 48);
        int xyz = (loc&3) | (loc>>2&3)<<8 | (loc>>4)<<16;
        if (lava) molten |= 1L << i;
        int rank = intensity | (lava ? 0 : POINT);
        if (rank > priority[i]) {
            priority[i] = rank;
            sums[i] = xyz;
            result[i] = id | loc << 15 | (lava ? 1 << 30 : 0);
        } else if ((result[i] & 32767) == id) {
            sums[i] += xyz;
            result[i] += 1 << 21;
        }
    }

    void beginPage() {
        molten = 0;
        Arrays.fill(result,0);
        Arrays.fill(priority,0);
    }

    // Sample eight octants per 4 m cell for long, diffuse thermal paths.
    // Only cells without emitters have a spare position/count field.
    // Emitting cells retain just the majority bit for coarse occlusion.
    void occluders(LevelChunkSection section) {
        if (section == null || section.hasOnlyAir()) return;
        for (int i=0;i<64;i++) {
            int x = (i&3)<<2, z = i&12, y = (i>>4)<<2;
            int mask = 0;
            for (int k=0;k<8;k++) {
                // Stratify each axis over all four coordinates. Always
                // sampling even coordinates misses entire one-block floors.
                int a = k&1, b = k>>2, c = k>>1 & 1;
                int dx = a*2 + (b^c), dy = b*2 + (a^c), dz = c*2 + (a^b);
                if (section.getBlockState(x+dx,y+dy,z+dz).isSolidRender()) mask |= 1 << k;
            }
            if (priority[i]==0) result[i] |= mask<<15;
            else if ((molten & (1L<<i)) != 0) {
                // Thermal transport needs lava even in a page dominated
                // by a single brighter lamp or a submerged magma block.
                // Keep that lamp's ID and population, trading its precise
                // position for two projected lava coverages (3 bits each).
                int area = (result[i]>>21 & 63)==63 ? 7 : projectedLava(section,x,y,z);
                result[i] = result[i] & ~(63<<15) | (area<<15) | 1<<30;
            }
            if (Integer.bitCount(mask)>=4) result[i] |= 1<<31;
        }
    }

    private static int projectedLava(LevelChunkSection section, int x, int y, int z) {
        int top = 0, lower = 0;
        for (int k=0;k<16;k++) {
            for (int h=3;h>=0;h--) {
                var block = section.getBlockState(x+(k&3),y+h,z+(k>>2));
                if (block.is(Blocks.LAVA)) {
                    if (h==3) top++;
                    else lower++;
                    break;
                }
                if (block.isSolidRender()) break;
            }
        }
        return (top*7+8)/16 | ((lower*7+8)/16)<<3;
    }

    // Reuse the exact state and biome reads of the near capture.
    void local(int x, int y, int z, int[] climate, boolean volcanic) {
        if (!contains(x,z) || (y-minY & ~15) != 0) return;
        int p = slot(x,y,z);
        pending.clear(p);
        edits.clear(p);
        if (climate == null) {
            clear(p);
            return;
        }
        if (volcanic) {
            for (int i=0;i<64;i++) result[i] |= (climate[i]>>17 & 7) << 27;
        }
        publish(p);
    }

    private void reduce(ClientLevel level, int p) {
        int y = minY + (p - minY & 15);
        int index = level.getSectionIndexFromSectionY(y);
        if (index < 0 || index >= level.getSectionsCount()) {
            clear(p);
            return;
        }
        int x = minX + ((p>>4) - minX & 31);
        int z = minZ + ((p>>9) - minZ & 31);
        var chunk = level.getChunkSource().getChunk(x,z,ChunkStatus.FULL,false);
        if (chunk == null) {
            clear(p);
            return;
        }
        LevelChunkSection section = chunk.getSection(index);
        boolean volcanic = level.dimension() == Level.NETHER;
        boolean luminous = !section.hasOnlyAir() && section.maybeHas(s -> catalog.emission(s) > 0);
        if (!volcanic && !luminous) {
            clear(p);
            return;
        }
        beginPage();
        if (luminous) {
            for (int j=0;j<4096;j++) {
                var state = section.getBlockState(j & 15,j >> 8,j >> 4 & 15);
                int intensity = catalog.emission(state);
                if (intensity == 0) continue;
                source(j,intensity,catalog.distantSlot(state),state.is(Blocks.LAVA));
            }
        }
        if (volcanic) {
            occluders(section);
            for (int i=0;i<64;i++) {
                var biome = section.getNoiseBiome(i & 3,i>>4,i>>2 & 3);
                result[i] |= VoxelWorld.volcanicBiome(biome) << 27;
            }
        }
        publish(p);
    }

    private void publish(int p) {
        boolean any = false, changed = false;
        long points = 0, areas = 0;
        for (int i=0;i<CELLS;i++) {
            // A group can contain both. Mark the type of the stored model
            // here. Its independent coverage flag still feeds medium queries.
            if ((priority[i] & POINT) != 0) points |= 1L << i;
            else if (priority[i] != 0) areas |= 1L << i;
            int n = 1+(result[i]>>21 & 63);
            // A single lamp remains exact. Groups use the centroid rather
            // than the first occupied corner. Keep thermal area codes intact.
            if (n>1 && priority[i]!=0 && (result[i] & (1<<30))==0) {
                int x = ((sums[i]&255) + n/2)/n;
                int z = ((sums[i]>>8&255) + n/2)/n;
                int y = ((sums[i]>>16) + n/2)/n;
                result[i] = (result[i] & ~(63<<15)) | (x | z<<2 | y<<4)<<15;
            }
            any |= result[i] != 0;
            changed |= words.get(p*STRIDE+i) != result[i];
        }
        if (!changed) return;
        result[CELLS] = (int)points;
        result[CELLS+1] = (int)(points >>> 32);
        result[CELLS+2] = (int)areas;
        result[CELLS+3] = (int)(areas >>> 32);
        occupied.set(p,any);
        words.put(p*STRIDE,result);
        dirty.set(p);
    }

    boolean flush(ClientLevel level, BiConsumer<Integer,ByteBuffer> upload) {
        long until = System.nanoTime()+650_000;
        int steps = 0;
        while (!ready()) {
            int p = edits.nextSetBit(0);
            if (p >= 0) edits.clear(p);
            else {
                p = pending.nextSetBit(cursor);
                if (p < 0) p = pending.nextSetBit(0);
                cursor = p+1;
            }
            pending.clear(p);
            reduce(level,p);
            if ((++steps & 3)==0 && System.nanoTime() >= until) break;
        }
        if (first) {
            // The device may still contain the previous dimension's volume.
            dirty.set(0,COUNT);
            first = false;
        }
        boolean changed = !dirty.isEmpty();
        for (int p=dirty.nextSetBit(0); p>=0;) {
            int end = dirty.nextClearBit(p);
            int offset = p * BYTES_PER_PAGE;
            upload.accept(offset,data.slice(offset,(end-p)*BYTES_PER_PAGE));
            p = dirty.nextSetBit(end);
        }
        dirty.clear();
        return changed;
    }
}
