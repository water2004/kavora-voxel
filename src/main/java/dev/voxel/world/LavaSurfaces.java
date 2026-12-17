package dev.voxel.world;

import dev.voxel.vk.WorldGrid;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.BitSet;
import java.util.function.BiConsumer;

/**
 * Merge exposed lava faces within their physical section. Each receiver
 * section integrates a short list analytically. A face outside this list
 * still contributes when a hemispherical ray reaches it.
 */
final class LavaSurfaces {
    private static final int LIMIT = 16;
    private static final int STRIDE = LIMIT + 1;
    static int bytes(WorldGrid grid) { return grid.pages()*STRIDE*Integer.BYTES; }

    private final WorldGrid grid;

    private final int[] cells;
    private final BitSet active = new BitSet(), changed = new BitSet();
    private final int[][] patches;
    private final int[] planes = new int[6*256], merged = new int[6*4096];
    private final int[] lists;
    private final float[] weights;
    private final ByteBuffer upload;
    private boolean rebuild = true;

    LavaSurfaces(WorldGrid grid,int[] cells) {
        this.grid = grid;
        patches = new int[grid.pages()][];
        lists = new int[grid.pages()*STRIDE];
        weights = new float[lists.length];
        upload = ByteBuffer.allocateDirect(bytes(grid)).order(ByteOrder.nativeOrder());
        this.cells = cells;
    }

    // Mark the opposite side of a section boundary too. Edits in an
    // entirely solid page can open a previously sealed pool next door.
    void changed(int page, boolean lava) {
        if (!lava && active.get(page)) {
            patches[page] = null;
            rebuild = true;
        }
        active.set(page, lava);
        changed.set(page);
        int x = grid.pageX(page), y = grid.pageY(page), z = grid.pageZ(page);
        for (int d=-1; d<=1; d+=2) {
            changed.set(grid.slot(x+d,y,z));
            changed.set(grid.slot(x,y+d,z));
            changed.set(grid.slot(x,y,z+d));
        }
    }

    void flush(int minX, int minY, int minZ, boolean moved, BiConsumer<Integer,ByteBuffer> submit) {
        changed.and(active);
        for (int p = changed.nextSetBit(0); p >= 0; p = changed.nextSetBit(p+1)) {
            int n = merge(p);
            if (patches[p] == null || patches[p].length != n || !Arrays.equals(patches[p],0,n,merged,0,n)) {
                patches[p] = Arrays.copyOf(merged,n);
                rebuild = true;
            }
        }
        changed.clear();
        if (!rebuild && (!moved || active.isEmpty())) return;
        Arrays.fill(lists,0);
        for (int p = active.nextSetBit(0); p >= 0; p = active.nextSetBit(p+1)) {
            int x = Math.floorMod(grid.pageX(p)-(minX>>4),grid.x())*16;
            int y = Math.floorMod(grid.pageY(p)-(minY>>4),grid.y())*16;
            int z = Math.floorMod(grid.pageZ(p)-(minZ>>4),grid.z())*16;
            for (int shape : patches[p]) distribute(x,y,z,shape);
        }
        upload.asIntBuffer().put(lists);
        submit.accept(0,upload.duplicate());
        rebuild = false;
    }

    // Edges can wrap here. A phantom face at the outer clip boundary
    // faces away from all resident probes and contributes zero.
    private boolean open(int x, int y, int z) {
        int p = grid.slot(x>>4,y>>4,z>>4);
        int i = (p << 12) | (x & 15) | (z & 15) << 4 | (y & 15) << 8;
        int k = cells[2*i] >>> 24;
        return k != 0 && k != BlockOptics.SOLID;
    }

    private void mark(int face, int h, int u, int v) {
        planes[(face << 8) | (h & 15) << 4 | (v & 15)] |= 1 << (u & 15);
    }

    // In each plane the two spanning axes follow the normal cyclically.
    private int merge(int page) {
        int ox = grid.pageX(page)*16, oy = grid.pageY(page)*16, oz = grid.pageZ(page)*16;
        for (int j = 0; j < 4096; j++) {
            if ((cells[2*(page*4096+j)] & BlockOptics.AREA) == 0) continue;
            int x = ox+(j & 15), y = oy+(j >> 8), z = oz+(j >> 4 & 15);
            if (open(x-1,y,z)) mark(0,x,y,z);
            if (open(x+1,y,z)) mark(1,x,y,z);
            if (open(x,y-1,z)) mark(2,y,z,x);
            if (open(x,y+1,z)) mark(3,y,z,x);
            if (open(x,y,z-1)) mark(4,z,x,y);
            if (open(x,y,z+1)) mark(5,z,x,y);
        }
        int count = 0;
        for (int i = 0; i < planes.length; i++) {
            while (planes[i] != 0) {
                int face = i >> 8, h = i >> 4 & 15, v = i & 15;
                int u = Integer.numberOfTrailingZeros(planes[i]);
                int width = Integer.numberOfTrailingZeros(~(planes[i] >>> u));
                int mask = ((1 << width)-1) << u;
                int height = 0;
                do {
                    planes[i+height++] &= ~mask;
                } while (v+height < 16 && (planes[i+height] & mask) == mask);
                int pos = switch (face >> 1) {
                    case 0 -> h | v << 7 | u << 14;
                    case 1 -> v | u << 7 | h << 14;
                    default -> u | h << 7 | v << 14;
                };
                merged[count++] = pos | (width-1) << 20 | (height-1) << 24 | face << 28;
            }
        }
        return count;
    }

    private void distribute(int ox,int oy,int oz,int patch) {
        int x = ox+(patch & 15), z = oz+(patch >> 7 & 15), y = oy+(patch >> 14 & 15);
        int w = 1+(patch >> 20 & 15), h = 1+(patch >> 24 & 15);
        int axis = patch >> 29;
        float cx = x + .5f*(axis==0 ? 1 : axis==1 ? h : w);
        float cy = y + .5f*(axis==0 ? w : axis==1 ? 1 : h);
        float cz = z + .5f*(axis==0 ? h : axis==1 ? w : 1);
        for (int j = Math.max(0,(y>>4)-2); j <= Math.min(grid.y()-1,(y>>4)+2); j++) {
            float dy = j*16+8-cy;
            for (int k = Math.max(0,(z>>4)-2); k <= Math.min(grid.z()-1,(z>>4)+2); k++) {
                float dz = k*16+8-cz;
                for (int i = Math.max(0,(x>>4)-2); i <= Math.min(grid.x()-1,(x>>4)+2); i++) {
                    float dx = i*16+8-cx;
                    float facing = axis==0 ? dx : axis==1 ? dy : dz;
                    if (((patch & 1<<28) != 0 ? facing : -facing) < -8) continue;
                    float score = w*h/(4+dx*dx+dy*dy+dz*dz);
                    int at = (i + grid.x()*(k + grid.z()*j))*STRIDE;
                    int count = lists[at];
                    if (count==LIMIT && weights[at+LIMIT]>=score) continue;
                    int t = Math.min(count+1,LIMIT);
                    lists[at] = t;
                    while (t>1 && weights[at+t-1]<score) {
                        weights[at+t] = weights[at+t-1];
                        lists[at+t] = lists[at+t-1];
                        t--;
                    }
                    weights[at+t] = score;
                    // A face is at most two sections from its receiver. Store local positions
                    // biased by two sections so the word is independent of the window size.
                    lists[at+t] = (x-i*16+32) | (z-k*16+32)<<7 | (y-j*16+32)<<14
                            | (w-1)<<21 | (h-1)<<25 | (patch>>>28)<<29;
                }
            }
        }
    }
}
