package dev.voxel.world;

import dev.voxel.vk.WorldGrid;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.function.BiConsumer;

/** Geometry acceleration only. One 4³ occupancy summary and one lossless
 * point-emitter bitset per brick, in the same XZY order as the cells. */
final class VoxelBricks {
    static int bytes(WorldGrid grid) { return grid.pages()*64*12; }

    private final int count;
    private final ByteBuffer data;
    private final long[] water = new long[64], sources = new long[64];
    private final int[] summary = new int[64];
    private final int[] cells;
    private final BiConsumer<Integer,ByteBuffer> upload;
    private boolean initial = true;

    VoxelBricks(WorldGrid grid, int[] cells, BiConsumer<Integer,ByteBuffer> upload) {
        count = grid.pages()*64;
        data = ByteBuffer.allocateDirect(bytes(grid)).order(ByteOrder.nativeOrder());
        this.cells = cells;
        this.upload = upload;
    }

    void capture(int page, boolean unloaded) {
        Arrays.fill(sources, 0);
        Arrays.fill(summary, unloaded ? -1 : 0);
        Arrays.fill(water, 0);
        long cutouts = 0;
        if (!unloaded) {
            for (int i = 0; i < 4096; i++) {
                int src = 2 * (page * 4096 + i);
                int type = cells[src] >>> 24;
                if (type <= 1) continue;
                int emission = cells[src + 1] >>> 24 & 15;
                int brick = (i >>> 2 & 3) | (i >>> 4 & 12) | (i >>> 6 & 48);
                if ((cells[src] & BlockOptics.SHEETS) != 0) cutouts |= 1L << brick;
                if (type == BlockOptics.THIN && emission == 0) continue;
                int bit = (i & 3) | (i >>> 2 & 12) | (i >>> 4 & 48);
                long flag = 1L << bit;
                if (type == BlockOptics.WATER) water[brick] |= flag;
                else summary[brick] = -1;
                if ((cells[src] & BlockOptics.AREA) == 0 && emission != 0) sources[brick] |= flag;
            }
        }
        boolean geometryChanged = false, sourcesChanged = false;
        int base = page * 64 * 4, mask = count * 4 + page * 64 * 8;
        for (int i = 0; i < 64; i++) {
            int value = summary[i];
            if (value == 0 && water[i] != 0) {
                // Only complete bottom layers can be skipped as a single water plane.
                int bits = Long.bitCount(water[i]);
                value = (bits & 15) == 0 && (water[i] & (water[i]+1)) == 0 ? bits / 16 : -1;
            }
            if ((cutouts & (1L << i)) != 0) value |= 8;
            if (data.getInt(base + i*4) != value) {
                data.putInt(base + i*4, value);
                geometryChanged = true;
            }
            if (data.getLong(mask + i*8) != sources[i]) {
                data.putLong(mask + i*8, sources[i]);
                sourcesChanged = true;
            }
        }
        if (!initial && geometryChanged) upload.accept(base, data.slice(base, 64*4));
        if (!initial && sourcesChanged) upload.accept(mask, data.slice(mask, 64*8));
    }

    void flush() {
        if (initial) upload.accept(0,data.duplicate());
        initial = false;
    }
}
