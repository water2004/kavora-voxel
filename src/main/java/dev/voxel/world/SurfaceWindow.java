package dev.voxel.world;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.BitSet;
import java.util.LinkedHashSet;
import java.util.function.BiConsumer;
import org.joml.Matrix4fc;

import static dev.voxel.world.DistantStore.*;

/** Projection-driven exterior mesh residency. Only drawn chunks replace column intersections. */
public final class SurfaceWindow {
    private static final int GROUP = 256, GROUPS = 16384, DRAW_LIMIT = 8192;
    private static final int MASK_BYTES = 8192;
    private static final int HEADER = MASK_BYTES + 4096*2;
    static final int QUADS = HEADER + GROUPS*8;
    private static final int INSTANCES = QUADS + SurfaceModels.BYTES;
    public static final int BYTES = DistantWindow.ENABLED && DistantTerrain.SURFACES
            ? INSTANCES + GROUPS*GROUP*8 : 256;
    private static final int UNKNOWN = 0, REQUESTED = 1, ABSENT = 2, READY = 3;
    private static final class Page {
        final int x, z;
        final short[] edge = new short[64];
        int bottom, top, fallback, state, count, stamp;
        int[] groups;
        Page(int x, int z) { this.x = x; this.z = z; }
    }

    private final DistantArchive archive;
    private final Page[] pages = new Page[65536];
    private final long[] order = new long[65536];
    private final short[] peaks = new short[4096];
    private final BitSet touched = new BitSet(4096);
    private final LinkedHashSet<Page> resident = new LinkedHashSet<>();
    private final BitSet allocated = new BitSet(GROUPS);
    private final ByteBuffer header = SurfaceModels.direct(QUADS);
    private final BiConsumer<Integer,ByteBuffer> upload;
    private SurfaceModels models;
    private SurfaceRecord work;
    private Page building;
    private int stamp, used, candidates, drawGroups;
    private boolean changed, waiting, dirty;
    private final org.joml.Matrix4f rankedView = new org.joml.Matrix4f();
    private int lastX, lastY, lastZ, lastHeight, lastRadius;

    SurfaceWindow(DistantArchive archive, BiConsumer<Integer,ByteBuffer> upload) {
        this.archive = archive;
        this.upload = upload;
    }

    void reset(DistantModels source) {
        archive.cancelSurfaces();
        Arrays.fill(pages,null);
        resident.clear();
        allocated.clear();
        building = null;
        work = null;
        candidates = used = drawGroups = 0;
        Arrays.fill(peaks,Short.MIN_VALUE);
        models = new SurfaceModels(source,this);
        changed = true;
    }

    private static int index(int x, int z) { return (x&255) | (z&255)<<8; }

    private void discard(Page p) {
        if (p == building) {
            work = null;
            building = null;
            models.reset();
        }
        if (p.groups != null) {
            for (int g : p.groups) allocated.clear(g);
            used -= p.groups.length;
            p.groups = null;
            resident.remove(p);
            changed = true;
        }
        p.state = UNKNOWN;
        dirty = true;
    }

    void invalidate(int x, int z) {
        var p = pages[index(x,z)];
        if (p!=null && p.x==x && p.z==z) discard(p);
    }

    // Only a continuous 16-block solid run certifies an occluder at a
    // seam. Short roofs, stairs, leaves and unobserved neighbours do not.
    boolean solid(int x, int z, int i, int y) {
        var p = pages[index(x,z)];
        return p!=null && p.x==x && p.z==z && y<p.edge[i] && y>=p.edge[i]-16;
    }

    private static int tile(int x,int z) { return ((x>>2)&63) + ((z&252)<<4); }

    void observe(int x, int z, int bottom, int top, int fallback, int[] words) {
        int i = index(x,z);
        var p = pages[i];
        boolean existing = p!=null && p.x==x && p.z==z;
        if (!existing) {
            if (p!=null) discard(p);
            pages[i] = p = new Page(x,z);
        }
        // Four edges ordered west/east/north/south. A live edit can
        // expose the side of a mesh that is already resident next door.
        int sides = 0;
        for (int j=0; j<64; ++j) {
            int k = j&15;
            int v = words[2*switch (j>>4) {
                case 0 -> k*16;
                case 1 -> k*16+15;
                case 2 -> k;
                default -> k+240;
            }];
            short ceiling = DistantColumns.kind(v)==DistantColumns.SOLID && DistantColumns.drop(v)==0
                    && DistantColumns.thickness(v)==16 ? (short)Math.ceilDiv((short)v,9) : Short.MIN_VALUE;
            if (ceiling!=p.edge[j]) sides |= 1<<(j>>4);
            p.edge[j] = ceiling;
        }
        if (existing && sides!=0) {
            if ((sides&1)!=0) invalidate(x-1,z);
            if ((sides&2)!=0) invalidate(x+1,z);
            if ((sides&4)!=0) invalidate(x,z-1);
            if ((sides&8)!=0) invalidate(x,z+1);
        }
        int group = tile(x,z);
        if (touched.get(group) && (p.top!=top || p.fallback!=Math.max(top-23,fallback))) changed = true;
        p.fallback = Math.max(top-23,fallback);
        if (top>peaks[group]) {
            peaks[group] = (short)top;
            changed = true;
        }
        if (p.bottom!=bottom || p.top!=top) dirty = true;
        p.bottom = bottom;
        p.top = top;
    }

    private static float length(float x, float y, float z) {
        return (float)Math.sqrt(x*x+y*y+z*z);
    }

    // Test the actual camera planes against a conservative world-space AABB.
    // A small guard band allows turning while the next pages are in flight.
    private int rank(int x, int y, int z, int radius, int height, Matrix4fc m, int cx, int cz) {
        float focal = length(m.m01(),m.m11(),m.m21());
        float range = Math.min(1880, height*.5f*focal/3.2f);
        float pad = 11, guard = 1.12f;
        int side = Math.min(128, (int)Math.ceil((range+pad)/16));
        int count = 0;
        for (int iz = Math.max(cz-128,(z>>4)-side); iz <= Math.min(cz+127,(z>>4)+side); ++iz) {
            for (int ix = Math.max(cx-128,(x>>4)-side); ix <= Math.min(cx+127,(x>>4)+side); ++ix) {
                int i = index(ix,iz);
                var p = pages[i];
                if (p == null || p.x!=ix || p.z!=iz || p.top<=-32768 || p.state==ABSENT) continue;
                float dx = ix*16+8-x, dz = iz*16+8-z;
                float dy = .5f*(p.top+p.bottom)-y-10, hy = .5f*(p.top-p.bottom)+18;
                float horizontal = (float)Math.sqrt(dx*dx+dz*dz);
                if (Math.max(horizontal+12,Math.abs(dy)+hy)<radius-24) continue;
                float d = length(dx,Math.max(0,Math.abs(dy)-hy),dz);
                if (d>range+12) continue;
                float far = dx*m.m03()+dy*m.m13()+dz*m.m23()
                        + pad*(Math.abs(m.m03())+Math.abs(m.m23())) + hy*Math.abs(m.m13());
                if (far<=0) continue;
                float u = Math.abs(dx*m.m00()+dy*m.m10()+dz*m.m20());
                float v = Math.abs(dx*m.m01()+dy*m.m11()+dz*m.m21());
                float ex = pad*(Math.abs(m.m00())+Math.abs(m.m20())) + hy*Math.abs(m.m10());
                float ey = pad*(Math.abs(m.m01())+Math.abs(m.m21())) + hy*Math.abs(m.m11());
                if (u>guard*far+ex || v>guard*far+ey) continue;
                float score = d+.31f*(u+Math.max(0,v-ey))-(p.state==READY ? 16 : 0);
                order[count++] = ((long)Math.round(score*16)<<16) | i;
            }
        }
        Arrays.sort(order,0,count);
        return count;
    }

    // The draw list is a single tightly packed stream of page references.
    // A page may consist of non-contiguous groups, so cycling a slot never
    // requires moving or re-uploading its neighbours.
    private void publish(Page p) {
        var data = models.instances.flip();
        p.count = data.remaining()/8;
        int n = Math.ceilDiv(p.count,GROUP);
        if (n == 0) {
            p.state = ABSENT;
            return;
        }
        while (used+n>GROUPS) {
            Page victim = resident.getFirst();
            if (victim.stamp==stamp) {
                p.state = UNKNOWN;
                return;
            }
            discard(victim);
        }
        p.groups = new int[n];
        int cursor = 0;
        for (int i=0; i<n;) {
            int start = allocated.nextClearBit(cursor);
            int next = allocated.nextSetBit(start);
            int end = Math.min(next<0 ? GROUPS : next,start+n-i);
            allocated.set(start,end);
            int bytes = Math.min((end-start)*GROUP*8,data.limit()-i*GROUP*8);
            upload.accept(INSTANCES+start*GROUP*8,data.slice(i*GROUP*8,bytes));
            for (int g=start; g<end; ++g) p.groups[i++] = g;
            cursor = end;
        }
        used += n;
        resident.add(p);
        p.state = READY;
        changed = true;
    }

    private void stream() {
        long deadline = System.nanoTime()+480_000;
        for (int i=0; i<64 && System.nanoTime()<deadline; i++) {
            if (building==null) {
                var next = archive.pollSurface();
                if (next==null) break;
                int x = x(next.getKey()), z = z(next.getKey());
                var p = pages[index(x,z)];
                if (p==null || p.x!=x || p.z!=z || p.state!=REQUESTED) continue;
                if (next.getValue()==SurfaceRecord.EMPTY) {
                    p.state = ABSENT;
                    continue;
                }
                building = p;
                work = next.getValue();
                models.reset();
            }
            if (!models.build(building.x,building.z,work,deadline)) return;
            publish(building);
            building = null;
            work = null;
        }
    }

    public boolean ready() { return !waiting && building==null; }
    public int instances() { return drawGroups*GROUP; }

    public void update(int x, int y, int z, int height, int radius, Matrix4fc vp) {
        if (archive.failure()!=null || models==null) {
            drawGroups = 0;
            waiting = false;
            return;
        }
        stream();
        models.flush(upload);
        // Static cameras (including temporal jitter) can reuse both the
        // selection and the draw list. Guard planes absorb subpixel motion.
        if (!dirty && !changed && !waiting && x==lastX && y==lastY && z==lastZ
                && lastHeight==height && lastRadius==radius && rankedView.equals(vp,.004f)) return;
        dirty = false;
        rankedView.set(vp);
        lastX=x; lastY=y; lastZ=z; lastHeight=height; lastRadius=radius;
        int cx = ((x+128)>>8)<<4, cz = ((z+128)>>8)<<4;
        candidates = rank(x,y,z,radius,height,vp,cx,cz);
        stamp++;
        int total = 0, issued = 0;
        waiting = false;
        for (int j=0; j<candidates; ++j) {
            var p = pages[(int)order[j]&65535];
            if (p.state!=READY) {
                waiting = true;
                if (p.state==UNKNOWN && issued<32) {
                    if (archive.requestSurface(key(p.x,p.z))) p.state = REQUESTED;
                    issued++;
                }
                continue;
            }
            if (total+p.groups.length>DRAW_LIMIT) break;
            if (p.stamp!=stamp-1) changed = true;
            p.stamp = stamp;
            total += p.groups.length;
            resident.addLast(p);
        }
        if (!changed && total==drawGroups) return;
        changed = false;
        drawGroups = total;
        if (total==0) return;
        for (int i=0; i<MASK_BYTES; i+=8) header.putLong(i,0);
        header.clear().position(MASK_BYTES);
        header.asShortBuffer().put(peaks);
        header.position(HEADER);
        touched.clear();
        for (int j=0; j<candidates; ++j) {
            int i = (int)order[j]&65535;
            var p = pages[i];
            if (p.stamp!=stamp) continue;
            int group = tile(p.x,p.z);
            if (!touched.get(group)) {
                // A covered surface leaves fluid and the terrain below
                // the shell to the column ray. Bound those paths per 64 m.
                int ceiling = Short.MIN_VALUE;
                for (int k=0; k<16; ++k) {
                    var q = pages[index((p.x&~3)+(k&3),(p.z&~3)+(k>>2))];
                    if (q!=null) ceiling = Math.max(ceiling,q.stamp==stamp ? q.fallback : q.top);
                }
                header.putShort(MASK_BYTES+group*2,(short)ceiling);
                touched.set(group);
            }
            int word = (i>>>5)*4;
            header.putInt(word,header.getInt(word) | (1<<(i&31)));
            int remaining = p.count;
            for (int g : p.groups) {
                header.putInt(g | Math.min(GROUP,remaining)<<16).putInt((p.x&65535) | p.z<<16);
                remaining -= GROUP;
            }
        }
        upload.accept(0,header.flip());
    }
}
