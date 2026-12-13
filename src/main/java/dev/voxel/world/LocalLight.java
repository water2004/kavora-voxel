package dev.voxel.world;

import java.util.BitSet;

/**
 * Bounded six-neighbour propagation of local emitter RGB. The componentwise maximum avoids
 * counting every voxel in a lava lake as an independent irradiance contribution. This is an
 * indirect/local light proxy, not the directional sun or the surface bounce estimator.
 */
final class LocalLight {
    private static final int CELLS = VoxelWorld.CELL_BYTES / 8;
    private static final int RGB = 0xffffff;
    private final OpticalPalette palette;
    private final int[] cells;
    private final BitSet dirty;
    private final int[] queue = new int[CELLS];
    private final boolean[] queued = new boolean[CELLS];
    private final int[] lit = new int[CELLS / 4096];
    private final int[] links = new int[6 * lit.length];
    private int head, tail;

    LocalLight(int[] cells, BitSet dirty, OpticalPalette palette) {
        this.palette = palette;
        this.cells = cells;
        this.dirty = dirty;
    }

    // Physical page neighbours in -x,+x,-z,+z,-y,+y order. Never cross a clip boundary.
    void link(int page, int xm, int xp, int zm, int zp, int ym, int yp) {
        int i = page * 6;
        links[i] = xm;
        links[i + 1] = xp;
        links[i + 2] = zm;
        links[i + 3] = zp;
        links[i + 4] = ym;
        links[i + 5] = yp;
    }

    void resetPage(int page) {
        lit[page] = 0;
    }

    void schedule(int index) {
        if (index < 0 || queued[index]) return;
        queued[index] = true;
        queue[tail++ & (CELLS - 1)] = index;
    }

    private int across(int index, int direction, int mask) {
        int page = links[(index >>> 12) * 6 + direction];
        return page < 0 ? -1 : page << 12 | (index & 4095) ^ mask;
    }

    /** Revisit lit faces when their neighbour is replaced or moves outside the volume. */
    void relink(BitSet replaced) {
        for (int page = 0; page < lit.length; page++) {
            if (lit[page] == 0) continue;
            for (int d = 0; d < 6; d++) {
                int other = links[page * 6 + d];
                if (other >= 0 && !replaced.get(other)) continue;
                int axis = d >> 1;
                int mask = 15 << (axis * 4);
                int start = page << 12 | (d & 1) * mask;
                int du = axis == 0 ? 16 : 1;
                int dv = axis == 2 ? 16 : 256;
                for (int v = 0; v < 16; v++) {
                    for (int u = 0; u < 16; u++) {
                        int i = start + v * dv + u * du;
                        if (rgb(i) == 0) continue;
                        schedule(i);
                        schedule(across(i, d, mask));
                    }
                }
            }
        }
    }

    void propagate(int budget) {
        // Re-evaluating each cell from its neighbours also handles removal. Strict attenuation
        // guarantees that an unpowered loop extinguishes, even for a wall or light edit mid-solve.
        while (head != tail && budget-- > 0) {
            int i = queue[head++ & (CELLS - 1)];
            queued[i] = false;
            int xm = (i & 15) == 0 ? across(i, 0, 15) : i - 1;
            int xp = (i & 15) == 15 ? across(i, 1, 15) : i + 1;
            int zm = (i & 240) == 0 ? across(i, 2, 240) : i - 16;
            int zp = (i & 240) == 240 ? across(i, 3, 240) : i + 16;
            int ym = (i & 3840) == 0 ? across(i, 4, 3840) : i - 256;
            int yp = (i & 3840) == 3840 ? across(i, 5, 3840) : i + 256;
            int material = cells[i * 2];
            int current = cells[i * 2 + 1];
            int emission = current >>> 24 & 15;
            int type = material >>> 24;
            int next = 0;
            if (emission != 0) {
                next = scale(palette.filter(material), emission * (emission + 1) * 256 / 240);
            } else if (type != 0 && type != BlockOptics.SOLID) {
                int a = maxRGB(rgb(xm), rgb(xp));
                int b = maxRGB(rgb(zm), rgb(zp));
                int c = maxRGB(rgb(ym), rgb(yp));
                next = transmit(material, maxRGB(maxRGB(a, b), c));
            }
            int previous = current & RGB;
            if (next == previous) continue;
            cells[i * 2 + 1] = current & ~RGB | next;
            int page = i >>> 12;
            dirty.set(page);
            if (previous == 0) lit[page]++;
            if (next == 0) lit[page]--;
            schedule(xm);
            schedule(xp);
            schedule(zm);
            schedule(zp);
            schedule(ym);
            schedule(yp);
        }
    }

    private int rgb(int i) {
        return i < 0 ? 0 : cells[i * 2 + 1] & RGB;
    }

    private static int maxRGB(int a, int b) {
        return Math.max(a & 255, b & 255) | Math.max(a & 65280, b & 65280) | Math.max(a & 0xff0000, b & 0xff0000);
    }

    private static int scale(int value, int factor) {
        return (((value & 0xff00ff) * factor + 0x800080) >>> 8 & 0xff00ff)
                | (((value & 0x00ff00) * factor + 0x008000) >>> 8 & 0x00ff00);
    }

    private int transmit(int material, int rgb) {
        int type = material >>> 24;
        int factor = switch (type) {
            case BlockOptics.AIR, BlockOptics.THIN, BlockOptics.GLASS -> 212;
            case BlockOptics.LEAVES, BlockOptics.WATER -> 175;
            case BlockOptics.PARTIAL -> 152;
            default -> 212 - 22 * Integer.bitCount(type);
        };
        int value = scale(rgb, factor);
        if (type == BlockOptics.GLASS) {
            material = palette.filter(material);
            int r = value & 255, g = value >> 8 & 255, b = value >> 16;
            r = r * (64 + (material & 255) * 3 / 4) >> 8;
            g = g * (64 + (material >> 8 & 255) * 3 / 4) >> 8;
            b = b * (64 + (material >> 16 & 255) * 3 / 4) >> 8;
            value = r | g << 8 | b << 16;
        }
        // Remove three codes of peak intensity without turning a distant warm lamp pure red.
        int peak = Math.max(value & 255, Math.max(value >> 8 & 255, value >> 16));
        return peak <= 3 ? 0 : scale(value, 256 - 768 / peak);
    }
}
