package dev.voxel.world;

import dev.voxel.settings.VideoSettings;
import dev.voxel.settings.VideoOption;
import dev.voxel.mixin.BiomeSeedAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Path;
import java.nio.ByteBuffer;
import java.util.function.BiConsumer;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.concurrent.CompletableFuture;

import static dev.voxel.world.DistantStore.*;

/** One client level. All public methods run on the client thread, including the upload sink. */
public final class DistantTerrain implements AutoCloseable {
    public interface Sink {
        /** Contents are borrowed until this call returns. Ignore coordinates outside the GPU window. */
        void chunk(int chunkX, int chunkZ, DistantChunk volume, int[][] palette);
        /** A new baked model set requires recoloring resident chunks. Clear and re-request the window. */
        default void reset() {}
    }

    public static final int MIN_SURFACE_BYTES = SurfaceWindow.minimumBytes(1);
    static long sliceNanos() { return VideoSettings.current().get(VideoOption.STREAM_US)*1000L; }
    public static final boolean SURFACES = VideoSettings.startup().on(VideoOption.MODELS);
    private static final BitSet ALL = new BitSet(256);
    static { ALL.set(0, 256); }
    private static final int MAX_PENDING = 8192;
    private final ClientLevel level;
    private final DistantArchive archive;
    private final SurfaceWindow surfaces;
    private final LinkedHashMap<Long, BitSet> pending = new LinkedHashMap<>();
    private final LinkedHashMap<Long, DistantChunk> recent = new LinkedHashMap<>(64, .75f, true);
    private DistantModels models;
    private DistantChunk.Capture scan;
    private DistantChunk coloring;
    private long scanKey, colorKey;
    private boolean closed;
    private int bootstrapX, bootstrapZ, diameter, cursor, recentBytes;
    private long dropped, capturedCount, restoredCount;

    public SurfaceWindow surfaces() { return surfaces; }

    public DistantTerrain(ClientLevel level, boolean islands, BiConsumer<Integer,ByteBuffer> upload, int surfaceBytes) {
        this.level = level;
        int sections=level.getSectionsCount();
        boolean detail=SURFACES && !islands && surfaceBytes>=SurfaceWindow.minimumBytes(sections);
        archive = new DistantArchive(directoryFor(level),detail);
        surfaces = detail ? new SurfaceWindow(archive,upload,surfaceBytes,sections) : null;
    }

    private static Path directoryFor(ClientLevel level) {
        var client = Minecraft.getInstance();
        var local = client.getSingleplayerServer();
        var server = client.getCurrentServer();
        String identity;
        if (local != null) {
            identity = "save:" + local.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        } else if (server != null && server.ip != null && !server.ip.isBlank()) {
            identity = "server:" + server.ip;
        } else {
            return null; // No reliable identity. Never merge anonymous worlds.
        }
        long seed = ((BiomeSeedAccess) level.getBiomeManager()).voxel$biomeZoomSeed();
        return DistantStore.directory(client.gameDirectory.toPath(), identity, seed,
                level.dimension().identifier().toString(), level.getMinY(), level.getHeight());
    }

    public void chunkLoaded(ChunkPos pos) {
        enqueue(pos.pack(), -1);
    }

    public void blockChanged(BlockPos pos) {
        enqueue(key(pos.getX() >> 4, pos.getZ() >> 4), level.getSectionIndex(pos.getY()));
    }

    private void enqueue(long k, int section) {
        if (closed) return;
        boolean edit = section >= 0;
        // Never combine partial sections from two packet revisions.
        if (scan != null && k == scanKey) {
            scan = null;
            section = -1;
        }
        if (coloring != null && k == colorKey) discardColor();
        var bits = pending.get(k);
        if (bits == ALL) {
            if (edit) pending.putFirst(k, ALL);
            return;
        }
        if (bits == null && pending.size() >= MAX_PENDING) {
            pending.pollLastEntry();
            dropped++;
        }
        if (section < 0) bits = ALL;
        else {
            if (bits == null) bits = new BitSet(256);
            bits.set(section);
        }
        if (edit) pending.putFirst(k, bits);
        else pending.put(k, bits);
    }

    /** For newly allocated GPU slots clear first, then request. Missing chunks yield no callback. */
    public boolean request(int chunkX, int chunkZ) { return archive.request(chunkX, chunkZ, false); }
    /** Request 16x16 chunks. Region coordinates are chunk coordinates shifted right by four. */
    public boolean requestRegion(int regionX, int regionZ) { return archive.request(regionX, regionZ, true); }
    void cancelRequests() {
        if (surfaces!=null && models!=null) surfaces.reset(models);
        archive.cancelRequests();
        discardColor();
    }
    public int pendingChunks() { return pending.size() + (scan == null ? 0 : 1); }
    public long droppedChunks() { return dropped; }
    public long rejectedRecords() { return archive.rejected(); }
    public Throwable failure() { return archive.failure(); }

    public boolean caughtUp() {
        return cursor >= diameter*diameter && pendingChunks() == 0 && coloring == null && !archive.reading()
                && (surfaces == null || surfaces.ready());
    }
    public long captured() { return capturedCount; }
    public long restored() { return restoredCount; }

    private void discardColor() {
        if (models != null) models.discard();
        coloring = null;
    }

    private boolean publish(long key, DistantChunk snapshot, Sink sink, long deadline) {
        int x = x(key), z = z(key);
        int[][] palette=models.color(snapshot,x,z,deadline);
        if (palette==null) {
            colorKey = key;
            coloring = snapshot;
            return false;
        }
        coloring = null;
        sink.chunk(x,z,snapshot,palette);
        return true;
    }

    /** Soft 600 microsecond budget, including sink work. Check between section batches and new models. */
    public void pump(VoxelWorld local, int cameraX, int cameraZ, Sink sink) {
        if (closed) return;
        long deadline = System.nanoTime() + sliceNanos();
        if (models == null || models.optics != local.distantOptics()) {
            boolean reload = models != null;
            models = new DistantModels(level, local.distantOptics());
            if (surfaces != null && !reload) surfaces.reset(models);
            int radius = Minecraft.getInstance().options.getEffectiveRenderDistance() + 3;
            bootstrapX = (cameraX >> 4) - radius;
            bootstrapZ = (cameraZ >> 4) - radius;
            diameter = 2 * radius + 1;
            cursor = 0;
            if (reload) {
                cancelRequests();
                sink.reset();
            }
        }
        var chunks = level.getChunkSource();
        // One bounded bootstrap catches chunks delivered before the observer attached.
        for (int n = 0; n < 64 && cursor < diameter * diameter && System.nanoTime() < deadline; n++, cursor++) {
            int cx = bootstrapX + cursor % diameter, cz = bootstrapZ + cursor / diameter;
            long k = key(cx, cz);
            if (!pending.containsKey(k) && chunks.getChunk(cx, cz, ChunkStatus.FULL, false) != null) enqueue(k, -1);
        }
        if (coloring != null && !publish(colorKey, coloring, sink, deadline)) return;
        // Cull unloaded keys in larger batches after teleporting. No snapshot work for stale keys.
        int probes = 0, captured = 0;
        int liveLimit = pending.size() > 64 ? 16 : 4;
        while (probes++ < 128 && (scan != null || !pending.isEmpty()) && archive.space()
                && System.nanoTime() < deadline) {
            long k = scan == null ? pending.firstEntry().getKey() : scanKey;
            var chunk = chunks.getChunk(x(k), z(k), ChunkStatus.FULL, false);
            if (chunk == null) {
                if (scan == null) pending.pollFirstEntry();
                scan = null;
                continue;
            }
            if (scan == null) {
                var changes = pending.pollFirstEntry().getValue();
                scanKey = k;
                scan = new DistantChunk.Capture(changes == ALL ? null : recent.get(k), changes);
            }
            var current = models.capture(chunk, scan, deadline);
            if (current == null) return;
            scan = null;
            var previous = recent.put(k, current);
            recentBytes += current.weight - (previous == null ? 0 : previous.weight);
            while (recentBytes > (32 << 20)) {
                recentBytes -= recent.pollFirstEntry().getValue().weight;
            }
            archive.observed(k, current);
            if (surfaces != null) surfaces.invalidate(x(k),z(k));
            capturedCount++;
            if (!publish(k, current, sink, deadline)) return;
            if (++captured == liveLimit) break;
        }
        for (int n = 0; n < 128 && System.nanoTime() < deadline; n++) {
            var entry = archive.poll();
            if (entry == null) break;
            restoredCount++;
            if (!publish(entry.getKey(), entry.getValue(), sink, deadline)) return;
        }
    }

    /** Stop accepting requests and drain staged writes asynchronously. */
    @Override
    public void close() {
        closed = true;
        archive.close();
        pending.clear();
        recent.clear();
        scan = null;
        coloring = null;
        models = null;
    }

    public CompletableFuture<Void> closed() { return archive.closed; }
}
