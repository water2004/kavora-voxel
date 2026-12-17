package dev.voxel.terrain;

import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.map.ChunkTracker;
import net.caffeinemc.mods.sodium.client.render.chunk.map.ChunkTrackerHolder;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Util;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/** Preserve Sodium's resident geometry when a pack starts consuming extra attributes.
 * The native vertex layout is unchanged and its decoder ignores the extra bits. */
public final class MeshCapture implements AutoCloseable {
    private static volatile boolean attributes;
    private static long captureSince=Long.MIN_VALUE;
    private ClientLevel level;
    private static TerrainGeometry consumer;

    public static boolean attributes() { return attributes; }
    public static boolean active() { return consumer!=null; }
    public static void upload(ChunkBuildOutput mesh) { if (consumer!=null) consumer.upload(mesh); }
    public static void remove(int x,int y,int z) { if (consumer!=null) consumer.remove(x,y,z); }
    public static void reset() { if (consumer!=null) consumer.reset(); }

    public void update(ClientLevel current,boolean materials,TerrainGeometry geometry,boolean replaced) {
        boolean layoutChange=materials!=attributes || (materials && replaced);
        boolean worldChange=current!=level;
        boolean refresh=geometry!=consumer || (geometry!=null && geometry.refreshing());
        if (!layoutChange && !worldChange && !refresh) return;

        attributes=materials;
        level=current;
        if (consumer!=geometry) reset();
        consumer=geometry;
        if (worldChange || refresh || layoutChange) reset();
        boolean consuming=materials || consumer!=null;
        if (worldChange || !consuming) captureSince=Long.MIN_VALUE;
        if (worldChange || current==null || !consuming || !(layoutChange || consumer!=null && refresh)) return;

        // Queue replacements through the ordinary rebuild budget, never drop the
        // visible meshes or recreate the entire renderer on a pack switch.
        var renderer=SodiumWorldRenderer.instanceNullable();
        if (renderer==null) return;
        captureSince=Util.getNanos();
        ChunkTracker.forEachChunk(ChunkTrackerHolder.get(current).getReadyChunks(),(x,z)->{
            var chunk=current.getChunkSource().getChunk(x,z,ChunkStatus.FULL,false);
            if (chunk==null) return;
            var sections=chunk.getSections();
            for (int i=0;i<sections.length;i++) {
                if (!sections[i].hasOnlyAir()) renderer.scheduleRebuildForChunk(x,current.getMinSectionY()+i,z,false);
            }
        });
    }

    /** Sodium cannot mark an in-flight first build dirty until it is installed. */
    public static boolean ready(ChunkBuildOutput mesh) {
        if (mesh.chunkCaptureTime>=captureSince) return true;
        var section=mesh.section;
        SodiumWorldRenderer.instance().scheduleRebuildForChunk(
                section.getChunkX(),section.getChunkY(),section.getChunkZ(),false);
        return false;
    }

    @Override public void close() {
        level = null;
        attributes = false;
        captureSince=Long.MIN_VALUE;
        reset();
        consumer=null;
    }
}
