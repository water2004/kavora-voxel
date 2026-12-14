package dev.voxel.world;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.function.BiConsumer;

/**
 * Three camera-centred rings of observed columns. One chunk page is one
 * contiguous upload, with an absolute-coordinate tag and a model generation.
 * A wrapped or stale slot can never turn into terrain in a different world.
 */
public final class DistantWindow implements DistantTerrain.Sink {
    public static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("voxel.horizon", "true"));
    private static final int LEVELS = 3;
    private static final int EMPTY = -32768;
    private static final int HEADER = 4352; // 256 aligned. First two ivec4 + 256 region records.
    private static final int[] OFFSETS = new int[LEVELS];
    private static int generation;
    public static final int BYTES;
    static {
        int size = HEADER;
        for (int level = 0; level < LEVELS; level++) {
            int side = 64 << level;
            OFFSETS[level] = size;
            size += side * side * pageBytes(level);
        }
        BYTES = ENABLED ? size : HEADER;
    }

    // Maxima are in integral metres. The last level has one column per
    // 4x4 footprint so the intermediate maxima are redundant there.
    static int pageBytes(int level) {
        return 16 + (level < 2 ? 32 : 0) + (2048 >> (2*level)) + (level==0 ? 1024 : 0);
    }

    static int offset(int level, int x, int z) {
        int side = 64 << level;
        int i = (x & (side-1)) + (z & (side-1))*side;
        return OFFSETS[level] + i*pageBytes(level);
    }

    private static ByteBuffer direct(int size) {
        return ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder());
    }

    private final ByteBuffer header = direct(HEADER);
    private final IntBuffer regions = header.asIntBuffer();
    private final ByteBuffer page = direct(pageBytes(0));
    private final IntBuffer data = page.asIntBuffer();
    private final int[] columns = new int[DistantColumns.WORDS];
    private final int[] heights = new int[16];
    // Four occupancy bits per 2x2 chunk group. Header words 1032..1063
    // contain one bit per nonempty group for sparse light queries.
    private final byte[] lights = new byte[32*32];
    private final DistantTerrain archive;
    private final BiConsumer<Integer,ByteBuffer> upload;
    private int id, centerX, centerZ;
    private int minX, minZ, maxX, maxZ, top, bottom;
    private boolean initialized, dirty;
    private long pages;

    public DistantWindow(DistantTerrain archive, BiConsumer<Integer,ByteBuffer> upload) {
        this.archive = archive;
        this.upload = upload;
        reset();
    }

    public static void invalidate(BiConsumer<Integer,ByteBuffer> upload) {
        upload.accept(0, direct(HEADER));
    }

    @Override
    public void reset() {
        // Only render-thread code allocates generations. Zero belongs to
        // the initial vkCmdFillBuffer, including on a device recreation.
        id = ++generation;
        initialized = false;
        dirty = true;
        minX = minZ = Integer.MAX_VALUE;
        maxX = maxZ = Integer.MIN_VALUE;
        top = EMPTY;
        bottom = 256;
        Arrays.fill(lights, (byte)0);
        for (int row = 0; row < 32; row++) regions.put(1032+row, 0);
        for (int i = 0; i < 256; i++) regions.put(11+4*i, 0);
    }

    private static int detail(int regionX, int regionZ, int cx, int cz) {
        int x = regionX - (cx >> 4), z = regionZ - (cz >> 4);
        int ring = Math.max(Math.max(x,-1-x),Math.max(z,-1-z));
        return ring < 2 ? 0 : ring < 4 ? 1 : ring < 8 ? 2 : LEVELS;
    }

    private void move(int x, int z) {
        if (initialized && centerX == x && centerZ == z) return;
        // Request by growing shells of 256 m regions, nearest first.
        // Crossing a boundary refills only entering and refining strips.
        boolean jump = !initialized || Math.abs(x-centerX) >= 128 || Math.abs(z-centerZ) >= 128;
        if (jump) {
            if (initialized) reset();
            archive.cancelRequests();
        }
        if (!requestStrips(x,z,jump) && !jump && archive.failure()==null) {
            // A succession of large moves can leave old strips ahead of
            // current requests in the bounded queue. Only the current 256
            // regions matter. All valid resident GPU pages remain usable.
            archive.cancelRequests();
            requestStrips(x,z,true);
        }
        centerX = x;
        centerZ = z;
        initialized = dirty = true;
    }

    private boolean requestStrips(int x, int z, boolean jump) {
        for (int radius = 1; radius <= 8; radius++) {
            for (int dx = -radius; dx < radius; dx++) {
                for (int dz = -radius; dz < radius; dz++) {
                    if (dx > -radius && dx < radius-1 && dz > -radius && dz < radius-1) continue;
                    int rx = (x >> 4)+dx, rz = (z >> 4)+dz;
                    if (jump || detail(rx,rz,x,z) < detail(rx,rz,centerX,centerZ)) {
                        if (!archive.requestRegion(rx,rz)) return false;
                    }
                }
            }
        }
        return true;
    }

    public void update(VoxelWorld local, int cameraX, int cameraZ) {
        int x = ((cameraX+128) >> 8) << 4, z = ((cameraZ+128) >> 8) << 4;
        move(x,z);
        archive.pump(local,cameraX,cameraZ,this);
        // Model replacement can reset the window during pump.
        move(x,z);
        if (dirty) {
            regions.put(0,centerX).put(1,centerZ).put(2,id).put(3,top);
            regions.put(4,minX).put(5,minZ).put(6,maxX).put(7,maxZ);
            regions.put(1064,bottom);
            upload.accept(0,header.clear());
            dirty = false;
        }
    }

    private void updateLights(int x, int z, boolean lit) {
        int col = (x&63)>>1, row = (z&63)>>1;
        int index = col+32*row;
        int member = 1 << ((x&1) + 2*(z&1));
        int before = lights[index];
        int after = lit ? before | member : before & ~member;
        if (before == after) return;
        lights[index] = (byte)after;
        int bits = regions.get(1032+row);
        regions.put(1032+row, after == 0 ? bits & ~(1<<col) : bits | (1<<col));
    }

    @Override
    public void chunk(int x, int z, int[] words, int[] materials, int[] gaps) {
        int first = detail(x >> 4,z >> 4,centerX,centerZ);
        if (first == LEVELS) return;
        int highest = EMPTY, emitters = 0;
        Arrays.fill(heights,EMPTY);
        for (int i = 0; i < 256; i++) {
            int v = words[2*i];
            if (DistantColumns.kind(v) <= DistantColumns.EMPTY) continue;
            int y = Math.ceilDiv(DistantColumns.ninths(v, archive.islands),9);
            if (archive.islands) bottom = Math.min(bottom,DistantColumns.islandBase(v));
            int index = ((i >> 2) & 3) + ((i >> 4) & 12);
            heights[index] = Math.max(heights[index],y);
            if (DistantColumns.kind(v) == DistantColumns.EMISSIVE) emitters |= 1 << index;
            highest = Math.max(highest,y);
        }
        if (first == 0) updateLights(x,z,emitters != 0);
        // Signed metre ceiling and the same 4x4 tile layout used above.
        data.put(0,x).put(1,z).put(2,id).put(3,(highest & 65535) | (emitters << 16));
        for (int i = 0; i < 8; i++)
            data.put(4+i, (heights[2*i] & 65535) | (heights[2*i+1] << 16));

        // The high-detail pages can evict their toroidal neighbours. Keep
        // the coarser copy so the old chunk stays drawable on demotion.
        int[] source = words;
        for (int level = 0; level < LEVELS; level++) {
            if (level > 0) {
                DistantColumns.reduce(source, 32 >> level, columns, archive.islands);
                source = columns;
            }
            if (level < first) continue;
            data.put(level == 2 ? 4 : 12, source, 0, DistantColumns.WORDS >> (level*2));
            // The metre ring retains the two optical palette indices.
            // Coarse pages use only their spatially averaged sRGB colours.
            if (level == 0) {
                data.put(12 + DistantColumns.WORDS, materials);
                // Colour is recoverable from the palette on un-tinted End
                // structures. Use the pair of RGB565s for two air cuts.
                if (gaps != null) for (int i = 0; i < 256; i++) {
                    if (gaps[i] == 0 || (materials[i] & 65535) == 0 || (materials[i] >>> 16) == 0) continue;
                    data.put(13 + 2*i, gaps[i]);
                    data.put(12 + DistantColumns.WORDS + i, materials[i] | Integer.MIN_VALUE);
                }
            }
            upload.accept(offset(level,x,z),page.clear().limit(pageBytes(level)));
            pages++;
        }
        int rx = x >> 4, rz = z >> 4;
        int at = 8 + 4*((rx & 15) + (rz & 15)*16);
        if (regions.get(at+3) == 0 || regions.get(at)!=rx || regions.get(at+1)!=rz) {
            regions.put(at,rx).put(at+1,rz).put(at+2,EMPTY).put(at+3,0);
        }
        int tile = ((x >> 2)&3) + (z&12);
        regions.put(at+2,Math.max(regions.get(at+2),highest));
        regions.put(at+3,regions.get(at+3) | (1 << tile));
        top = Math.max(top,highest);
        minX = Math.min(minX,x);
        minZ = Math.min(minZ,z);
        maxX = Math.max(maxX,x+1);
        maxZ = Math.max(maxZ,z+1);
        dirty = true;
    }

    public long uploadedPages() { return pages; }
}
