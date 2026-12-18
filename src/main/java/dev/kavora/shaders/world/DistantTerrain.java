package dev.kavora.shaders.world;

import dev.kavora.shaders.settings.VideoSettings;
import dev.kavora.shaders.settings.VideoOption;
import dev.kavora.shaders.mixin.BiomeSeedAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Path;
import java.nio.ByteBuffer;
import java.util.function.BiConsumer;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.concurrent.CompletableFuture;

import static dev.kavora.shaders.world.DistantStore.*;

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
    private final ClientLevel level;
    private final DistantArchive archive;
    private final SurfaceWindow surfaces;
    private final LinkedHashMap<Long,BitSet> edits=new LinkedHashMap<>();
    private final LinkedHashMap<Long,DistantChunk.Source> localOnly=new LinkedHashMap<>();
    private final DistantChunk.Capture capture;
    private DistantModels models;
    private DistantChunk coloring;
    private long colorKey;
    private boolean closed;
    private int bootstrapX, bootstrapZ, diameter, cursor;
    private long restoredCount;

    public SurfaceWindow surfaces() { return surfaces; }

    public DistantTerrain(ClientLevel level, boolean islands, BiConsumer<Integer,ByteBuffer> upload, int surfaceBytes) {
        this.level = level;
        int sections=level.getSectionsCount();
        boolean detail=SURFACES && !islands && surfaceBytes>=SurfaceWindow.minimumBytes(sections);
        capture = new DistantChunk.Capture(level.getMinY()>>4,level.registryAccess().lookupOrThrow(Registries.BIOME));
        archive = new DistantArchive(directoryFor(level),detail,capture);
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

    private LevelChunk loaded(long k) {
        return level.getChunkSource().getChunk(x(k),z(k),ChunkStatus.FULL,false);
    }

    public void chunkLoaded(ChunkPos pos) {
        if (closed) return;
        long k=key(pos.x(),pos.z());
        edits.remove(k);
        var chunk=loaded(k);
        if (chunk!=null) observe(k,chunk,null);
    }

    public void unload(LevelChunk chunk) {
        var pos=chunk.getPos();
        long k=key(pos.x(),pos.z());
        var dirty=edits.remove(k);
        if (!closed && dirty!=null) observe(k,chunk,dirty);
    }

    public void blockChanged(BlockPos pos) {
        if (closed || level.isOutsideBuildHeight(pos)) return;
        long k=key(pos.getX()>>4,pos.getZ()>>4);
        edits.computeIfAbsent(k,unused->new BitSet()).set(level.getSectionIndex(pos.getY()));
    }

    private void flushEdits() {
        for (var e:edits.entrySet()) {
            var chunk=loaded(e.getKey());
            if (chunk!=null) observe(e.getKey(),chunk,e.getValue());
        }
        edits.clear();
    }

    private void observe(long k,LevelChunk chunk,BitSet changed) {
        if (coloring!=null && colorKey==k) discardColor();
        // A surface read may have been queued before this revision. Retire
        // it now, even if the new volume will be delivered via a disk read.
        if (surfaces!=null) surfaces.invalidate(x(k),z(k));
        var source=DistantChunk.Source.copy(chunk.getSections(),changed);
        if (archive.failure()==null) archive.observe(k,source);
        else localOnly.put(k,source);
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
    public int pendingChunks() { return edits.size()+localOnly.size()+archive.pending(); }
    public long rejectedRecords() { return archive.rejected(); }
    public Throwable failure() { return archive.failure(); }

    public boolean caughtUp() {
        return cursor >= diameter*diameter && pendingChunks() == 0 && coloring == null && !archive.reading()
                && (surfaces == null || surfaces.ready());
    }
    public long captured() { return archive.captured(); }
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

    /** Share the streaming budget between live scans and archive restoration. */
    public void pump(VoxelWorld local, int cameraX, int cameraZ, Sink sink) {
        if (closed) return;
        long deadline = System.nanoTime() + sliceNanos();
        if (models == null || models.catalog != local.catalog()) {
            boolean reload = models != null;
            models = new DistantModels(level, local.catalog());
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
        flushEdits();
        // The observer owns all subsequent packets. Bootstrap only the
        // packets which arrived before the renderer was attached.
        while (cursor<diameter*diameter && System.nanoTime()<deadline) {
            long k=key(bootstrapX+cursor%diameter, bootstrapZ+cursor/diameter);
            cursor++;
            var chunk=loaded(k);
            if (chunk!=null) observe(k,chunk,null);
        }
        if (coloring!=null && !publish(colorKey,coloring,sink,deadline)) return;
        while (System.nanoTime()<deadline) {
            var entry=archive.poll();
            if (entry==null) {
                var next=localOnly.pollFirstEntry();
                if (next==null) return;
                entry=new DistantArchive.Published(next.getKey(),capture.build(next.getValue(),null),true);
            }
            long k=entry.key();
            if (!entry.observed()) restoredCount++;
            if (!publish(k,entry.chunk(),sink,deadline)) return;
        }
    }

    /** Stop accepting requests and drain staged writes asynchronously. */
    @Override
    public void close() {
        flushEdits();
        closed = true;
        archive.close();
        localOnly.clear();
        coloring = null;
        models = null;
    }

    public CompletableFuture<Void> closed() { return archive.closed; }
}
