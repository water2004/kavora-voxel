package dev.voxel.vk;

import java.util.Random;

/** Two independent, tileable void-and-cluster rank fields. Generated once
 * at build time. No sampled assets or vendor-specific shader libraries. */
final class ShadowNoise {
    private static final int SIDE = Pass.DISK_TILE;
    private static final int COUNT = SIDE * SIDE;
    private final boolean[] dots = new boolean[COUNT];
    private final double[] density = new double[COUNT];
    private final double[] kernel = new double[COUNT];

    static byte[] generate() {
        var out = new byte[2 * COUNT];
        var random = new Random(0x4b56);
        for (int channel = 0; channel < 2; channel++)
            new ShadowNoise().rank(random, out, channel);
        return out;
    }

    private void rank(Random random, byte[] out, int channel) {
        for (int i = 0; i < COUNT; i++) {
            int x = i % SIDE, y = i / SIDE;
            int u = Math.min(x, SIDE - x), v = Math.min(y, SIDE - y);
            kernel[i] = StrictMath.exp(-(u*u + v*v) / (2 * 1.5 * 1.5));
        }
        for (int remaining = COUNT / 2; remaining > 0;) {
            int i = random.nextInt(COUNT);
            if (!dots[i]) {
                place(i, true);
                remaining--;
            }
        }
        // Relax the half-tone until moving the tightest cluster no
        // longer decreases the pair energy. The complementary pattern
        // provides the upper half of the rank ordering.
        while (true) {
            int cluster = peak(true);
            place(cluster, false);
            int empty = peak(false);
            boolean settled = density[cluster] <= density[empty] + 1e-10;
            place(settled ? cluster : empty, true);
            if (settled) break;
        }
        boolean[] seed = dots.clone();
        for (int rank = COUNT / 2 - 1; rank >= 0; rank--) {
            int i = peak(true);
            out[2*i + channel] = (byte)(rank * 256 / COUNT);
            place(i, false);
        }
        for (int i = 0; i < COUNT; i++) if (seed[i]) place(i, true);
        for (int rank = COUNT / 2; rank < COUNT; rank++) {
            int i = peak(false);
            out[2*i + channel] = (byte)(rank * 256 / COUNT);
            place(i, true);
        }
    }

    private int peak(boolean filled) {
        int best = -1;
        for (int i = 0; i < COUNT; i++) {
            if (dots[i] == filled && (best < 0 ||
                    (filled ? density[i] > density[best] : density[i] < density[best]))) best = i;
        }
        return best;
    }

    private void place(int i, boolean filled) {
        dots[i] = filled;
        double sign = filled ? 1.0 : -1.0;
        for (int y = 0; y < SIDE; y++) {
            int row = ((y + i / SIDE) % SIDE) * SIDE;
            for (int x = 0; x < SIDE; x++)
                density[row + (x + i) % SIDE] += sign * kernel[y*SIDE + x];
        }
    }
}
