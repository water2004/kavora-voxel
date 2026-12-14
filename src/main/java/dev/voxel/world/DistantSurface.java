package dev.voxel.world;

import java.util.BitSet;

import static dev.voxel.world.DistantColumns.*;

/** Collapse an observed column to two intervals. Only the Overworld has an infinite floor. */
final class DistantSurface {
    // Scan-only class. Several blocks of snow and their fractional cap
    // share one upper interval so the second layer can describe the rock.
    static final int SNOW = 8, LAVA = 9;

    interface Source {
        int minY();
        int top(int x, int z);
        int sample(int x, int y, int z); // 0 skips air/details. Low byte is kind << 4 | top in ninths. End adds a state tag.
        String material(int x, int y, int z);
        boolean solid(int x, int y, int z);
    }

    private final DistantChunk previous;
    private final BitSet edits;
    private final DistantChunk.Builder result = new DistantChunk.Builder();
    private final boolean islands;
    private int cursor;
    private int meshFloor;
    DistantChunk columns;
    SurfaceRecord.Builder builder;
    SurfaceRecord shell;

    DistantSurface(DistantChunk previous, BitSet edits, boolean islands) {
        this.islands = islands;
        this.previous = previous;
        this.edits = edits;
    }

    /** No level or mutable section references are retained between client frames. */
    DistantChunk advance(Source source, long deadline) {
        if (cursor == 0) meshFloor = Math.max(source.minY(),source.top(0, 0));
        for (; cursor < 256; cursor++) {
            int i = cursor;
            if ((i & 7) == 0 && System.nanoTime() - deadline >= 0) return null;
            int x = i & 15, z = i >> 4;
            // Mesh coverage must be independent of the two optical layers.
            // Stop only where opaque material fills the entire chunk from
            // the base of the world. An edit can open or close this floor.
            if (!islands && meshFloor > source.minY()) {
                int base = source.minY();
                while (base <= meshFloor && source.solid(x, base, z)) base++;
                meshFloor = Math.min(meshFloor, Math.max(source.minY(), base - 1));
            }
            if (previous != null && !edits.get(i)) {
                result.copy(i, previous);
                continue;
            }
            int y = source.top(x, z), bottom = source.minY();
            int surface = 0;
            while (y >= bottom && (surface = source.sample(x, y, z)) == 0) y--;
            if (y < bottom) {
                result.set(i, EMPTY << 16, 0, null, null);
                continue;
            }

            if (islands) {
                captureIsland(source, i, x, z, y, surface);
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
            // Measure the run to its actual end. Neither a thick roof nor
            // a long fluid fall says anything about what is under it.
            if (kind == SOLID) {
                // A change of material (including an embedded lamp) does
                // not create a geometric boundary within an opaque body.
                while (below >= bottom && source.solid(x, below, z)) below--;
            } else {
                while (below >= bottom && connected(kind, source.sample(x, below, z) >> 4)) below--;
            }
            int thickness = y - below;
            int drop = VOID;
            String floor = null;
            boolean wet = false;
            if (kind == SOLID && below < bottom) {
                // A deep homogeneous run is continuous terrain. Retain a sub-surface cliff color.
                drop = 0;
                floor = source.material(x, Math.max(bottom, y - 2), z);
            } else {
                // Skip lower foliage, see through gaps under a roof, and keep the actual seabed.
                for (; below >= bottom; below--) {
                    int k = source.sample(x, below, z) >> 4;
                    if (k == 0 || k == LEAVES || k == GLASS || (kind == WATER && k == WATER)) continue;
                    drop = y - below;
                    wet = k == WATER;
                    floor = source.material(x, below, z);
                    break;
                }
            }
            int stored = kind == SNOW ? PARTIAL : kind == LAVA ? EMISSIVE : kind;
            result.set(i, pack(top, stored, wet), span(thickness, drop), material, floor);
        }
        return result.finish(islands ? 0 : meshFloor);
    }

    // Preserve both exterior faces and the largest observed air gap.
    // For a continuous mass use the spare split for the first material
    // change, e.g. the meeting of an obsidian pillar and the island.
    private void captureIsland(Source source, int i, int x, int z, int top, int sample) {
        int base = top, gap = -1, upper = 1, lower = -1;
        int second = 0, third = 0;
        for (int y = top - 1; y >= 0; y--) {
            int next = source.sample(x, y, z);
            if (next == 0) continue;
            int air = base - y - 1;
            if (air > 0) {
                // The widest interval lives in the primary geometry. Keep
                // two more gaps for narrow bridges and the floors of a city.
                int candidate = air > gap ? (gap > 0 ? (lower + 1) | (top + 1 - upper) << 8 : 0)
                        : (y + 1) | (base << 8);
                if (width(candidate) > width(second)) {
                    third = second;
                    second = candidate;
                } else if (width(candidate) > width(third)) {
                    third = candidate;
                }
            }
            if (air > gap && (air > 0 || next != sample)) {
                upper = top - base + 1;
                lower = y;
                gap = air;
            }
            base = y;
        }
        int length = lower - base + 1;
        // Tall builds can exceed the two-run encoding. Preserve the
        // outer silhouette even there and never wrap a length field.
        boolean split = lower >= 0 && upper <= 64 && length <= 127;
        int kind = sample >> 4 & 15;
        int stored = kind == SNOW ? PARTIAL : kind == LAVA ? EMISSIVE : kind;
        result.set(i, island(top, base, stored, split ? upper : 1, split ? length : 0),
                split ? second | third << 16 : 0, source.material(x, top, z),
                split ? source.material(x, lower, z) : null);
    }

    private static int width(int cut) {
        return (cut >>> 8) - (cut & 255);
    }

    private static boolean connected(int upper, int next) {
        return upper == next && upper != PARTIAL && upper != EMISSIVE;
    }
}
