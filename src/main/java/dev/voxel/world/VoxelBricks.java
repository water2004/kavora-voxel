package dev.voxel.world;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.function.BiConsumer;

/** Geometry acceleration only. One 4³ occupancy summary and one lossless
 * point-emitter bitset per brick, in the same XZY order as the cells. */
final class VoxelBricks {
    private static final int COUNT = 256 * 64;
    private static final int START = VoxelWorld.CELL_BYTES + OpticalPalette.BYTES;
    private static final int VERSIONS = COUNT * 12;
    static final int BYTES = VERSIONS + 256 * Integer.BYTES;

    private final ByteBuffer data = ByteBuffer.allocateDirect(BYTES).order(ByteOrder.nativeOrder());
    private final long[] water = new long[64], sources = new long[64];
    private final int[] summary = new int[64];
    private final int[] cells;
    private final LavaSurfaces lava;
    private boolean initial = true;

    VoxelBricks(int[] cells) {
        this.cells = cells;
        lava = new LavaSurfaces(cells);
    }

    void capture(int page, boolean unloaded, int revision, BiConsumer<Integer, ByteBuffer> upload) {
        Arrays.fill(sources, 0);
        Arrays.fill(summary, unloaded ? -1 : 0);
        Arrays.fill(water, 0);
        boolean extended = false;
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
                if ((cells[src] & BlockOptics.AREA) != 0) extended = true;
                else if (emission != 0) sources[brick] |= flag;
            }
        }
        lava.changed(page,extended);
        boolean geometryChanged = false, sourcesChanged = false;
        int base = page * 64 * 4, mask = COUNT * 4 + page * 64 * 8;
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
        data.putInt(VERSIONS + page*4,revision);
        if (!initial && geometryChanged) upload.accept(START + base, data.slice(base, 64*4));
        if (!initial && sourcesChanged) upload.accept(START + mask, data.slice(mask, 64*8));
    }

    void flush(int x, int y, int z, boolean moved, boolean changed, BiConsumer<Integer,ByteBuffer> upload) {
        lava.flush(x, y, z, moved, upload);
        if (initial) upload.accept(START, data.duplicate());
        else if (changed) upload.accept(START + VERSIONS, data.slice(VERSIONS,BYTES - VERSIONS));
        initial = false;
    }
}
