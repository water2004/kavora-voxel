package dev.voxel.terrain;

import dev.voxel.vk.RayMeshes;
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
    private boolean rays;

    public static boolean attributes() { return attributes; }

    public void update(ClientLevel current, boolean materials, boolean geometry, boolean replaced) {
        // Ray meshes also consume material IDs from the compact vertex stream.
        boolean packed = materials || geometry;
        boolean layoutChange = packed != attributes || (packed && replaced);
        boolean worldChange = current != level;
        boolean refresh = geometry != rays || (geometry && replaced);
        if (!layoutChange && !worldChange && !refresh) return;

        attributes = packed;
        level = current;
        rays = geometry;
        if (worldChange || refresh) RayMeshes.capture(geometry);
        if (worldChange || !packed) captureSince=Long.MIN_VALUE;
        if (worldChange || current==null || !packed || !(layoutChange || geometry && refresh)) return;

        // A new ray consumer also needs uploads when the vertex data is unchanged.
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
        attributes = rays = false;
        captureSince=Long.MIN_VALUE;
        RayMeshes.capture(false);
    }
}
