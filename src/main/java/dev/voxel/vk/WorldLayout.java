package dev.voxel.vk;

import dev.voxel.settings.VideoOption;
import dev.voxel.settings.VideoSettings;
import dev.voxel.world.DistantTerrain;

/** One VMA buffer, five descriptor ranges. Keep the addressable world prefix
 * within the signed byte offsets used by the Java upload path. */
record WorldLayout(int surfaceOffset, int worldBytes) {
    // Directional transmission, three pairs of diffuse hemispheres and a working copy.
    static final long FIELD_BYTES = 64 * 40 * 64 * (8 + 7 * 8);
    private static final long MIB = 1L << 20;
    private static final int ALIGN = 256;

    static WorldLayout plan(DeviceProfile device, int local, boolean horizon) {
        var settings = VideoSettings.startup();
        return fit(device.storageRange, device.allocationLimit, local,
                horizon ? settings.get(VideoOption.TERRAIN_MIB) : 0, settings.get(VideoOption.MODEL_MIB),
                horizon && DistantTerrain.SURFACES ? DistantTerrain.MIN_SURFACE_BYTES : 0);
    }

    static WorldLayout fit(long range, long limit, int local, int terrainMiB, int modelMiB, int minSurface) {
        long space = Math.min(Integer.MAX_VALUE, limit - FIELD_BYTES - CloudFields.PHASE_BYTES) - local;
        if (local <= 0 || local % ALIGN != 0 || Math.max(local, FIELD_BYTES) > range || space < 2 * ALIGN)
            throw new IllegalStateException("World buffer does not fit: local=" + local +
                    ", maxStorageBufferRange=" + range + ", maxMemoryAllocationSize=" + limit);

        // Each binding must have a legal nonzero range even with distant terrain disabled.
        long pages = Math.min(Math.max(ALIGN, terrainMiB * MIB), Math.min(range, space - ALIGN)) & -ALIGN;
        long requested = modelMiB > 0 ? modelMiB * MIB : Math.ceilDiv(local + pages / 2, MIB) * MIB;
        long capacity = Math.min(requested, Math.min(range, space - pages)) & -ALIGN;
        long surface = minSurface > 0 && capacity >= minSurface ? capacity : ALIGN;
        return new WorldLayout((int)(local + pages), (int)(local + pages + surface));
    }
}
