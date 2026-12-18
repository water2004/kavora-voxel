package dev.kavora.shaders.vk;

import dev.kavora.shaders.settings.VideoOption;
import dev.kavora.shaders.settings.VideoSettings;
import dev.kavora.shaders.world.DistantTerrain;

/** One VMA allocation for the selected streams. Keep the addressable world prefix
 * within the signed byte offsets used by the Java upload path. */
record WorldLayout(int surfaceOffset, int worldBytes) {
    private static final long MIB = 1L << 20;
    private static final int ALIGN = 256;

    static WorldLayout plan(DeviceProfile device, int local, boolean horizon, boolean models) {
        var settings = VideoSettings.startup();
        return fit(device.storageRange, device.allocationLimit, local,
                horizon ? settings.get(VideoOption.TERRAIN_MIB) : 0, settings.get(VideoOption.MODEL_MIB),
                models && horizon && DistantTerrain.SURFACES ? DistantTerrain.MIN_SURFACE_BYTES : 0);
    }

    static WorldLayout fit(long range, long limit, int local, int terrainMiB, int modelMiB, int minSurface) {
        long space = Math.min(Integer.MAX_VALUE, limit) - local;
        if (local <= 0 || local % ALIGN != 0 || range < ALIGN || space < 2 * ALIGN)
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
