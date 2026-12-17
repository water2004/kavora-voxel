package dev.voxel.terrain;

import dev.voxel.vk.RayMeshes;
import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.minecraft.client.multiplayer.ClientLevel;

/** Chunk encoding is a residency decision. A skipped frame, alternate camera
 * or menu must never flip the layout of a worker's partially built mesh. */
public final class MeshCapture implements AutoCloseable {
    private static volatile boolean attributes;
    private ClientLevel level;
    private boolean rays;

    public static boolean attributes() { return attributes; }

    public void update(ClientLevel current, boolean materials, boolean geometry, boolean replaced) {
        // Ray meshes also consume material IDs from the compact vertex stream.
        boolean packed = materials || geometry;
        boolean layoutChange = packed != attributes;
        boolean worldChange = current != level;
        boolean refresh = geometry != rays || (geometry && replaced);
        if (!layoutChange && !worldChange && !refresh) return;

        attributes = packed;
        level = current;
        rays = geometry;
        if (worldChange || refresh) RayMeshes.capture(geometry);
        // No resident mesh to rebuild on initial load. A new ray consumer
        // needs previously uploaded sections even if the layout is identical.
        if (!worldChange && current != null && (layoutChange || (geometry && refresh))) {
            var renderer = SodiumWorldRenderer.instanceNullable();
            if (renderer != null) renderer.reload();
        }
    }

    @Override public void close() {
        level = null;
        attributes = rays = false;
        RayMeshes.capture(false);
    }
}
