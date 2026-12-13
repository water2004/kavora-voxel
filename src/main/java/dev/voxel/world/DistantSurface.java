package dev.voxel.world;

import java.util.BitSet;

import static dev.voxel.world.DistantColumns.*;

/** Collapse a fully delivered column into one upper interval and a floor, allowing an air gap. */
final class DistantSurface {
    // Scan-only class. Several blocks of snow and their fractional cap
    // share one upper interval so the second layer can describe the rock.
    static final int SNOW = 8, LAVA = 9;

    interface Source {
        int minY();
        int top(int x, int z);
        int sample(int x, int y, int z); // kind << 4 | local top height in ninths. 0 skips air/details.
        String material(int x, int y, int z);
    }

    private final DistantChunk previous;
    private final BitSet edits;
    private final DistantChunk.Builder result = new DistantChunk.Builder();
    private int cursor;

    DistantSurface(DistantChunk previous, BitSet edits) {
        this.previous = previous;
        this.edits = edits;
    }

    /** No level or mutable section references are retained between client frames. */
    DistantChunk advance(Source source, long deadline) {
        for (; cursor < 256; cursor++) {
            int i = cursor;
            if ((i & 7) == 0 && System.nanoTime() - deadline >= 0) return null;
            if (previous != null && !edits.get(i)) {
                result.copy(i, previous);
                continue;
            }
            int x = i & 15, z = i >> 4;
            int y = source.top(x, z), bottom = source.minY();
            int surface = 0;
            while (y >= bottom && (surface = source.sample(x, y, z)) == 0) y--;
            if (y < bottom) {
                result.set(i, EMPTY << 16, null, null);
                continue;
            }

            int kind = surface >> 4, top = 9 * y + (surface & 15);
            int below = y - 1;
            int materialY = y;
            if (kind == SNOW && (surface & 15) < 9 && below >= bottom
                    && source.sample(x, below, z) >> 4 == LEAVES) {
                // Leaves always fill a whole cell. The fractional top of
                // a crown records a thin cap, preserving the open trunk gap.
                kind = LEAVES;
                materialY = below;
            }
            String material = source.material(x, materialY, z);
            while (below >= bottom && y - below < 16 && connected(kind, source.sample(x, below, z) >> 4)) {
                below--;
            }
            int thickness = y - below;
            // Long lava falls, like the surface water column, can run
            // past the four-bit thickness. Keep the bottom in drop.
            if (kind == LAVA && thickness == 16) {
                while (below >= bottom && y - below < VOID && source.sample(x, below, z) >> 4 == LAVA)
                    below--;
            }
            int drop = VOID;
            String floor = null;
            boolean wet = false;
            if (kind == SOLID && (thickness == 16 || below < bottom)) {
                // A deep homogeneous run is continuous terrain. Retain a sub-surface cliff color.
                drop = 0;
                floor = source.material(x, Math.max(bottom, y - 2), z);
            } else {
                // Skip lower foliage, see through gaps under a roof, and keep the actual seabed.
                for (; below >= bottom && y - below < VOID; below--) {
                    int k = source.sample(x, below, z) >> 4;
                    if (k == 0 || k == LEAVES || k == GLASS || (kind == WATER && k == WATER)) continue;
                    drop = y - below;
                    wet = k == WATER;
                    floor = source.material(x, below, z);
                    break;
                }
            }
            int stored = kind == SNOW ? PARTIAL : kind == LAVA ? EMISSIVE : kind;
            result.set(i, pack(top, stored, thickness, drop, wet), material, floor);
        }
        return result.finish();
    }

    private static boolean connected(int upper, int next) {
        return upper == next && upper != PARTIAL && upper != EMISSIVE;
    }
}
