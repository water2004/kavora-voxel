package dev.voxel.world;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.BitSet;
import java.util.function.BiConsumer;

/**
 * Each 4³ brick provides one GPU traversal summary plus a CPU mask of light
 * sources. A receiver tile gets up to eight detailed area-light tests and
 * up to 24 point visibility queries per probe. Beyond that, all emitters
 * contribute through the propagated light field.
 */
final class EmitterGrid {
    private static final int BRICKS = 256 * 64;
    private static final int TILES = 16 * 8 * 16;
    private static final int DETAIL_LIMIT = 8;
    private static final int LANES = 24;
    private static final int TILE_WORDS = LANES + 2;
    static final int BYTES = BRICKS * 4 + TILES * TILE_WORDS * 4;
    private static final int START = VoxelWorld.CELL_BYTES + OpticalPalette.BYTES;

    private final ByteBuffer data = ByteBuffer.allocateDirect(BYTES).order(ByteOrder.nativeOrder());
    private final IntBuffer words = data.asIntBuffer();
    private final long[] sources = new long[BRICKS];
    private final long[] water = new long[64];
    private final int[] summary = new int[64];
    private static final int[] STEPS = {0, -1, 1, -2, 2};
    private final BitSet emitting = new BitSet(BRICKS);
    private final int[] rows = new int[128];
    private final int[] occupied = new int[TILES];
    private final int[] physical = new int[BRICKS];
    private final int[] entries = new int[TILES * TILE_WORDS];
    private final int[] cells;
    private final LavaSurfaces lava;
    private boolean initial = true, rebuild = true;

    EmitterGrid(int[] cells) {
        this.cells = cells;
        lava = new LavaSurfaces(cells);
    }

    void capture(int page, boolean unloaded, BiConsumer<Integer, ByteBuffer> upload) {
        int start = page * 64;
        Arrays.fill(sources, start, start + 64, 0);
        Arrays.fill(summary, unloaded ? -1 : 0);
        Arrays.fill(water, 0);
        boolean extended = false;
        long cutouts = 0;
        if (!unloaded) {
            for (int i = 0; i < 4096; i++) {
                int src = 2 * (page * 4096 + i);
                int type = cells[src] >>> 24;
                int emission = cells[src + 1] >>> 24 & 15;
                if (type <= 1) continue;
                int brick = (i >>> 2 & 3) | (i >>> 4 & 12) | (i >>> 6 & 48);
                if ((cells[src] & BlockOptics.SHEETS) != 0) cutouts |= 1L << brick;
                if (type == BlockOptics.THIN && emission == 0) continue;
                int bit = (i & 3) | (i >>> 2 & 12) | (i >>> 4 & 48);
                long flag = 1L << bit;
                if (type == BlockOptics.WATER) water[brick] |= flag;
                else summary[brick] = -1;
                // Extended lava sheets are sampled by solid angle. They
                // still block rays and provide the coarse propagated field.
                if ((cells[src] & BlockOptics.AREA) != 0) extended = true;
                else if (emission != 0) sources[start + brick] |= flag;
            }
        }
        lava.changed(page,extended);
        boolean changed = false;
        for (int i = 0; i < 64; i++) {
            int slot = start + i;
            boolean lit = sources[slot] != 0;
            if (lit || emitting.get(slot)) rebuild = true;
            emitting.set(slot, lit);
            int value = summary[i];
            if (value == 0 && water[i] != 0) {
                // Only a contiguous bottom prefix of complete 4x4 layers can
                // be represented by a single water plane. Keep shores exact.
                int bits = Long.bitCount(water[i]);
                value = (bits & 15) == 0 && (water[i] & (water[i]+1)) == 0 ? bits / 16 : -1;
            }
            // Water transport and solid shadows still skip flat layers.
            // A colour ray must also intersect the cutouts inside the brick.
            if ((cutouts & (1L << i)) != 0) value |= 8;
            if (words.get(slot) == value) continue;
            words.put(slot, value);
            changed = true;
        }
        if (!initial && changed) upload.accept(START + start * 4, data.slice(start * 4, 256));
    }

    void flush(int minX, int minY, int minZ, boolean moved, BiConsumer<Integer, ByteBuffer> upload) {
        lava.flush(minX,minY,minZ,moved,upload);
        if (!rebuild && !moved) return;
        Arrays.fill(occupied, 0);
        Arrays.fill(entries, 0);
        boolean sparse = emitting.cardinality() < 192;
        Arrays.fill(rows, sparse ? 0 : 65535);
        for (int b = emitting.nextSetBit(0); b >= 0; b = emitting.nextSetBit(b+1)) {
            int page = b >> 6;
            int x = ((page & 7) * 16 - minX & 127) + (b & 3) * 4;
            int z = ((page >> 3 & 7) * 16 - minZ & 127) + (b >> 2 & 3) * 4;
            int y = ((page >> 6) * 16 - minY & 63) + (b >> 4 & 3) * 4;
            int tile = (x >> 3) | (z >> 3) << 4 | (y >> 3) << 8;
            int sub = (x >> 2 & 1) | (z >> 2 & 1) << 1 | (y >> 2 & 1) << 2;
            if (sparse && occupied[tile] == 0) {
                int pattern = (31 << (x >> 3)) >> 2 & 65535;
                for (int sy = Math.max(0, (y>>3)-2); sy <= Math.min(7, (y>>3)+2); sy++) {
                    for (int sz = Math.max(0, (z>>3)-2); sz <= Math.min(15, (z>>3)+2); sz++) {
                        rows[16*sy+sz] |= pattern;
                    }
                }
            }
            occupied[tile] |= 1 << sub;
            physical[tile * 8 + sub] = b;
        }
        for (int row = 0; row < rows.length; row++) {
            for (int bits = rows[row]; bits != 0; bits &= bits-1) gather(16*row+Integer.numberOfTrailingZeros(bits));
        }
        // Transition to filtered lighting on the approach to a crowded tile,
        // never switch the set of exact lights at a visible tile boundary.
        for (int t = 0; t < TILES; t++) {
            if (entries[t*TILE_WORDS] <= DETAIL_LIMIT/2) continue;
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
        int start = BRICKS * 4;
        words.put(start / 4, entries, 0, entries.length);
        if (initial) upload.accept(START, data.duplicate());
        else upload.accept(START + start, data.slice(start, entries.length * 4));
        initial = false;
        rebuild = false;
    }

    private static float axisDistance(int value, int tile) {
        return Math.max(Math.abs(value - (tile * 8 + 3.5f)) - 4, 0);
    }

    // Receiver-driven search. Once a tile is entirely handled by the all-emitter
    // field, adding thousands more emissive blocks cannot lengthen its list.
    private void gather(int tile) {
        int tx = tile & 15, tz = tile >> 4 & 15, ty = tile >> 8;
        int dst = TILE_WORDS * tile;
        int size = 0;
        for (int dy : STEPS) {
            int sy = ty + dy;
            if ((sy & ~7) != 0) continue;
            for (int dz : STEPS) {
                int sz = tz + dz;
                if ((sz & ~15) != 0) continue;
                for (int dx : STEPS) {
                    int sx = tx + dx;
                    if ((sx & ~15) != 0) continue;
                    int src = sx + 16 * (sz + 16 * sy);
                    int bits = occupied[src];
                    while (bits != 0) {
                        int sub = Integer.numberOfTrailingZeros(bits);
                        int b = physical[src * 8 + sub];
                        long mask = sources[b];
                        int baseX = sx * 8 + (sub & 1) * 4;
                        int baseZ = sz * 8 + (sub & 2) * 2;
                        int baseY = sy * 8 + (sub & 4);
                        while (mask != 0) {
                            int bit = Long.numberOfTrailingZeros(mask);
                            mask &= mask - 1;
                            int x = baseX + (bit & 3), z = baseZ + (bit >> 2 & 3), y = baseY + (bit >> 4);
                            int index = (b >> 6) * 4096 + (x & 15) + (z & 15) * 16 + (y & 15) * 256;
                            int radius = Math.min(14, 4 + (cells[2*index+1] >> 24 & 15));
                            float u = axisDistance(x, tx), v = axisDistance(y, ty), w = axisDistance(z, tz);
                            if (u*u + v*v + w*w >= radius*radius) continue;
                            if (size == LANES) {
                                entries[dst] = LANES + 1;
                                return;
                            }
                            entries[dst + 2 + size++] = x | z << 7 | y << 14;
                        }
                        bits &= bits - 1;
                    }
                }
            }
        }
        entries[dst] = size;
    }
}
