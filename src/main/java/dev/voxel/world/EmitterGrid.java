package dev.voxel.world;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.function.BiConsumer;

/**
 * Spatial candidates for finite shadow rays. A 4³ brick has 64 occupancy bits
 * and a separate 64-bit emitter mask. Eight nearby sources per receiver tile
 * are resolved geometrically. Crowded tiles keep the all-emitter light field.
 */
final class EmitterGrid {
    private static final int BRICKS = 256 * 64;
    private static final int TILES = 16 * 8 * 16;
    private static final int LANES = 8;
    private static final int TILE_WORDS = LANES + 2;
    static final int BYTES = BRICKS * 16 + TILES * TILE_WORDS * 4;
    private static final int START = VoxelWorld.CELL_BYTES + OpticalPalette.BYTES;

    private final ByteBuffer data = ByteBuffer.allocateDirect(BYTES).order(ByteOrder.nativeOrder());
    private final IntBuffer words = data.asIntBuffer();
    private final long[] masks = new long[128];
    private final float[] scores = new float[TILES * LANES];
    private final int[] entries = new int[TILES * TILE_WORDS];
    private final int[] cells;
    private boolean initial = true, rebuild = true;

    EmitterGrid(int[] cells) {
        this.cells = cells;
    }

    void capture(int page, boolean empty, BiConsumer<Integer, ByteBuffer> upload) {
        Arrays.fill(masks, 0);
        if (!empty) {
            for (int i = 0; i < 4096; i++) {
                int src = 2 * (page * 4096 + i);
                int type = cells[src] >>> 24;
                int emission = cells[src + 1] >>> 24 & 15;
                if (type <= 1 || (type == BlockOptics.THIN && emission == 0)) continue;
                int brick = (i >>> 2 & 3) | (i >>> 4 & 12) | (i >>> 6 & 48);
                int bit = (i & 3) | (i >>> 2 & 12) | (i >>> 4 & 48);
                long flag = 1L << bit;
                masks[brick * 2] |= flag;
                if (emission != 0) masks[brick * 2 + 1] |= flag;
            }
        }
        int start = page * 1024;
        boolean changed = false;
        for (int i = 0; i < masks.length; i++) {
            int offset = start + i * 8;
            if ((i & 1) != 0 && masks[i] != 0) rebuild = true;
            if (masks[i] == data.getLong(offset)) continue;
            data.putLong(offset, masks[i]);
            changed = true;
            if ((i & 1) != 0) rebuild = true;
        }
        if (!initial && changed) upload.accept(START + start, data.slice(start, 1024));
    }

    void flush(int minX, int minY, int minZ, boolean moved, BiConsumer<Integer, ByteBuffer> upload) {
        if (!rebuild && !moved) return;
        Arrays.fill(scores, 0);
        Arrays.fill(entries, 0);
        for (int b = 0; b < BRICKS; b++) {
            long mask = data.getLong(16 * b + 8);
            if (mask == 0) continue;
            int page = b >> 6;
            int x = ((page & 7) * 16 - minX & 127) + (b & 3) * 4;
            int z = ((page >> 3 & 7) * 16 - minZ & 127) + (b >> 2 & 3) * 4;
            int y = ((page >> 6) * 16 - minY & 63) + (b >> 4 & 3) * 4;
            int count = Long.bitCount(mask);
            // Coalesce a connected-looking luminous patch (e.g. lava) for direct
            // sampling. Indirect propagation still sees every emitting cell.
            while (mask != 0) {
                int bit = Long.numberOfTrailingZeros(mask);
                int u = bit & 3, w = bit >> 2 & 3, v = bit >> 4;
                int src = page * 4096 + (x & 15) + u + ((z & 15) + w) * 16 + ((y & 15) + v) * 256;
                int level = cells[src * 2 + 1] >> 24 & 15;
                insert(x + u, y + v, z + w, level, count > 4 ? count : 1);
                if (count > 4) break;
                mask &= mask - 1;
            }
        }
        // Transition to filtered lighting on the approach to a crowded tile,
        // never switch the set of exact lights at a visible tile boundary.
        for (int t = 0; t < TILES; t++) {
            if (entries[t*TILE_WORDS] <= LANES && (entries[t*TILE_WORDS+1] & (1 << 13)) == 0) continue;
            int x = t & 15, z = t >> 4 & 15, y = t >> 8;
            for (int v = -1; v <= 1; v++) {
                if ((y+v & ~7) != 0) continue;
                for (int w = -1; w <= 1; w++) {
                    if ((z+w & ~15) != 0) continue;
                    for (int u = -1; u <= 1; u++) {
                        if ((x+u & ~15) != 0) continue;
                        int neighbor = t + u + w*16 + v*256;
                        entries[neighbor*TILE_WORDS+1] |= 1 << (13 - u - 3*w - 9*v);
                    }
                }
            }
        }
        int start = BRICKS * 16;
        words.put(start / 4, entries, 0, entries.length);
        if (initial) upload.accept(START, data.duplicate());
        else upload.accept(START + start, data.slice(start, entries.length * 4));
        initial = false;
        rebuild = false;
    }

    private static float axisDistance(int value, int tile) {
        return Math.max(Math.abs(value - (tile * 8 + 3.5f)) - 4, 0);
    }

    private void insert(int x, int y, int z, int level, int count) {
        int source = x | z << 7 | y << 14 | count << 20;
        int radius = Math.min(14, 4 + level);
        for (int ty = Math.max(0, y-radius) >> 3; ty <= Math.min(63, y+radius) >> 3; ty++) {
            float dy = axisDistance(y, ty);
            for (int tz = Math.max(0, z-radius) >> 3; tz <= Math.min(127, z+radius) >> 3; tz++) {
                float dz = axisDistance(z, tz);
                for (int tx = Math.max(0, x-radius) >> 3; tx <= Math.min(127, x+radius) >> 3; tx++) {
                    float dx = axisDistance(x, tx);
                    float d2 = dx*dx + dy*dy + dz*dz;
                    if (d2 >= radius*radius) continue;
                    float a = 1 - d2/(radius*radius);
                    float score = level*level*a*a / (1 + d2);
                    int tile = tx + 16*(tz + 16*ty);
                    int ss = LANES * tile;
                    int dst = TILE_WORDS * tile;
                    entries[dst] += count;
                    if (count > 1) entries[dst+1] |= 1 << 13;
                    int i = LANES;
                    while (i > 0 && scores[ss+i-1] < score) {
                        if (i < LANES) {
                            scores[ss+i] = scores[ss+i-1];
                            entries[dst+2+i] = entries[dst+1+i];
                        }
                        i--;
                    }
                    if (i < LANES) {
                        scores[ss+i] = score;
                        entries[dst+2+i] = source;
                    }
                }
            }
        }
    }
}
