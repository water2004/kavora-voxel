package dev.voxel.world;

/**
 * 16x16 block columns. Output is uvec2[x + 16*z]. X carries geometry. Y packs
 * top RGB565 (red in bits 11..15) and secondary RGB565 (bits 16..31), both sRGB.
 * For absent chunks the entire slot must be cleared before reusing a ring position.
 */
public final class DistantColumns {
    public static final int WORDS = 512;
    public static final int UNKNOWN = 0, EMPTY = 1, SOLID = 2, WATER = 3, LEAVES = 4,
            GLASS = 5, PARTIAL = 6, EMISSIVE = 7;
    public static final int VOID = 255;

    private DistantColumns() {}

    // Signed absolute top in ninths. Thickness counts contiguous occupied blocks.
    // Drop is measured from ceil(top). 0 = continuous ground, 255 = no lower layer.
    // A lower water layer has height ceil(top) - drop - 1/9.
    static int pack(int ninths, int kind, int thickness, int drop, boolean lowerWater) {
        return (ninths & 65535) | kind << 16 | (thickness - 1) << 19
                | drop << 23 | (lowerWater ? 0x80000000 : 0);
    }

    // Vanilla End. Inclusive endpoints fit in bytes. A zero lower length
    // means one solid run between the endpoints, up to all 256 blocks.
    static int island(int upperY, int base, int kind, int upperLength, int lowerLength) {
        return upperY | (base << 8) | (kind << 16) | ((upperLength - 1) << 19) | (lowerLength << 25);
    }

    static int islandBase(int geometry) { return geometry >>> 8 & 255; }
    static int islandLower(int geometry) { return islandBase(geometry) + (geometry >>> 25) - 1; }
    static int ninths(int geometry, boolean islands) {
        return islands ? ((geometry & 255) + 1) * 9 : (short) geometry;
    }

    public static int kind(int geometry) { return geometry >>> 16 & 7; }
    public static int thickness(int geometry) { return (geometry >>> 19 & 15) + 1; }
    public static int drop(int geometry) { return geometry >>> 23 & 255; }
    public static boolean lowerWater(int geometry) { return geometry < 0; }

    // Coarsen one level. A 16-wide input becomes 8-wide, then 4, 2, 1.
    // Forward traversal allows destination == source. Keep one actual column
    // (second highest) rather than blending water/ground heights or growing a
    // single tall canopy across an entire coarse texel.
    public static void reduce(int[] source, int width, int[] destination, boolean islands) {
        if (width < 2 || width > 16 || (width & (width - 1)) != 0
                || source.length < width * width * 2 || destination.length < width * width / 2) {
            throw new IllegalArgumentException("Expected a 2/4/8/16 square of column pairs");
        }
        int dst = 0;
        for (int z = 0; z < width; z += 2) {
            for (int x = 0; x < width; x += 2) {
                int i = (x + z * width) * 2;
                int first = -1, second = -1;
                for (int j = 0; j < 4; j++) {
                    int k = i + (j & 1) * 2 + (j >> 1) * width * 2;
                    int type = kind(source[k]);
                    if (type == UNKNOWN) continue;
                    if (first < 0 || height(source[k], islands) > height(source[first], islands)) {
                        second = first;
                        first = k;
                    } else if (second < 0 || height(source[k], islands) > height(source[second], islands)) {
                        second = k;
                    }
                }
                if (first < 0) {
                    destination[dst++] = 0;
                    destination[dst++] = 0;
                    continue;
                }
                int pick = second < 0 || kind(source[second]) == EMPTY ? first : second;
                int shape = source[pick], kind = kind(shape);
                int r = 0, g = 0, b = 0, n = 0;
                for (int j = 0; j < 4; j++) {
                    int k = i + (j & 1) * 2 + (j >> 1) * width * 2;
                    if (kind(source[k]) != kind) continue;
                    int c = source[k + 1];
                    r += c >> 11 & 31;
                    g += c >> 5 & 63;
                    b += c & 31;
                    n++;
                }
                int top = ((r + n / 2) / n << 11) | ((g + n / 2) / n << 5) | (b + n / 2) / n;
                int colors = source[pick + 1] & 0xffff0000 | top;
                destination[dst++] = shape;
                destination[dst++] = colors;
            }
        }
    }

    private static int height(int geometry, boolean islands) {
        return kind(geometry) == EMPTY ? Integer.MIN_VALUE : ninths(geometry, islands);
    }
}
