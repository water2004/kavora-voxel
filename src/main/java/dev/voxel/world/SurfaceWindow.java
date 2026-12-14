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
    // The draw stream grows up, shared model templates grow down. They
    // compete only for bytes in the device's storage buffer allocation.
    static final int GROUP = 256, INSTANCE = 12;
    private static final int FLOOR_BYTES = 256*256*Short.BYTES;
    static final int HEADER = FLOOR_BYTES + 64*64*Short.BYTES;
    private static final float PIXELS = Float.parseFloat(System.getProperty("voxel.surfacePixels","2"));
    private final int groups, instancesAt;
    final int bytes;
    private static final int UNKNOWN = 0, REQUESTED = 1, ABSENT = 2, READY = 3;
    private static final class Page {
        final int x, z;
        final short[] edge = new short[64];
        int bottom, top, floor, fallback, state, count, stamp, priority;
        int[] groups;
        Page(int x, int z) { this.x = x; this.z = z; }
    }

    private final DistantArchive archive;
    private final Page[] pages = new Page[65536];
    private final long[] order = new long[65536];
    private final short[] peaks = new short[4096];
    private final BitSet touched = new BitSet(4096);
    private final LinkedHashSet<Page> resident = new LinkedHashSet<>();
    private final BitSet allocated = new BitSet();
    private final ByteBuffer header;
    private final BiConsumer<Integer,ByteBuffer> upload;
    private SurfaceModels models;
    private SurfaceRecord work;
    private Page building;
    private int stamp, used, candidates, drawGroups;
    private boolean changed, waiting, dirty;
    private final org.joml.Matrix4f rankedView = new org.joml.Matrix4f();
    private int lastX, lastY, lastZ, lastHeight, lastRadius;

    SurfaceWindow(DistantArchive archive, BiConsumer<Integer,ByteBuffer> upload, int bytes) {
        this.bytes = bytes;
        groups = (bytes-HEADER)/(GROUP*INSTANCE+8);
        instancesAt = HEADER+groups*8;
        header = SurfaceModels.direct(instancesAt);
        this.archive = archive;
        this.upload = upload;
    }

    int available() { return bytes-instancesAt; }

    private int capacity() { return (available()-models.templateBytes())/(GROUP*INSTANCE); }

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
        int floor = SurfaceRecord.floor(words);
        if (touched.get(group) && (p.top!=top || p.floor!=floor || p.fallback!=Math.max(floor,fallback))) changed = true;
        p.floor = floor;
        p.fallback = Math.max(floor,fallback);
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
        // One face spanning two samples meets the Nyquist criterion.
        // Zero requests all known geometry within the actual frustum.
        float range = PIXELS>0 ? height*.5f*focal/PIXELS : Float.POSITIVE_INFINITY;
        float pad = 11, guard = 1.12f;
        // 256 chunks is the extent of the shared backing column ring.
        int side = Math.min(128, (int)Math.ceil((range+pad)/16));
        int count = 0;
        for (int iz = Math.max(cz-128,(z>>4)-side); iz <= Math.min(cz+127,(z>>4)+side); ++iz) {
            for (int ix = Math.max(cx-128,(x>>4)-side); ix <= Math.min(cx+127,(x>>4)+side); ++ix) {
                int i = index(ix,iz);
                var p = pages[i];
                if (p == null || p.x!=ix || p.z!=iz || p.top<=-32768 || p.state==ABSENT) continue;
                float dx = ix*16+8-x, dz = iz*16+8-z;
                int floor = p.floor==Short.MIN_VALUE ? p.bottom : p.floor;
                float dy = .5f*(p.top+floor)-y, hy = .5f*(p.top-floor)+2;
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
        retireOverlaps();
        var data = models.instances.flip();
        p.count = data.remaining()/INSTANCE;
        int n = Math.ceilDiv(p.count,GROUP);
        if (n == 0 || n>capacity()) {
            p.state = ABSENT;
            return;
        }
        while (used+n>capacity()) {
            Page victim = resident.getFirst();
            if (victim.stamp==stamp) {
                for (var q : resident) if (q.priority>victim.priority) victim = q;
                if (victim.priority<=p.priority) {
                    p.state = UNKNOWN;
                    return;
                }
            }
            discard(victim);
        }
        p.groups = new int[n];
        int cursor = 0;
        for (int i=0; i<n;) {
            int start = allocated.nextClearBit(cursor);
            int next = allocated.nextSetBit(start);
            int end = Math.min(next<0 ? capacity() : next,start+n-i);
            allocated.set(start,end);
            int bytes = Math.min((end-start)*GROUP*INSTANCE,data.limit()-i*GROUP*INSTANCE);
            upload.accept(instancesAt+start*GROUP*INSTANCE,data.slice(i*GROUP*INSTANCE,bytes));
            for (int g=start; g<end; ++g) p.groups[i++] = g;
            cursor = end;
        }
        used += n;
        resident.add(p);
        p.state = READY;
        changed = true;
    }

    private void stream() {
        long deadline = System.nanoTime()+DistantTerrain.SLICE_NANOS;
        do {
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
        } while (System.nanoTime()<deadline);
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
        retireOverlaps();
        models.flush(upload);
        select(x,y,z,height,radius,vp);
    }

    private void retireOverlaps() {
        // Template growth may reclaim high-numbered groups. Retire
        // their complete pages before advertising the new draw list.
        if (allocated.length()>capacity()) {
            for (var page : resident.toArray(Page[]::new))
                if (page.groups[page.groups.length-1]>=capacity()) discard(page);
        }
    }

    private void select(int x, int y, int z, int height, int radius, Matrix4fc vp) {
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
        int total = 0;
        boolean room = true;
        waiting = false;
        for (int j=0; j<candidates; ++j) {
            var p = pages[(int)order[j]&65535];
            p.priority = j;
            if (total+Math.ceilDiv(p.count,GROUP)>capacity()) break;
            if (p.state!=READY) {
                waiting = true;
                if (p.state==UNKNOWN && room) {
                    room = archive.requestSurface(key(p.x,p.z));
                    if (room) p.state = REQUESTED;
                }
                continue;
            }
            if (p.stamp!=stamp-1) changed = true;
            p.stamp = stamp;
            total += p.groups.length;
            resident.addLast(p);
        }
        if (!changed && total==drawGroups) return;
        changed = false;
        drawGroups = total;
        if (total==0) return;
        header.clear();
        for (int i=0; i<FLOOR_BYTES; i+=8) header.putLong(0x7fff7fff7fff7fffL);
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
                header.putShort(FLOOR_BYTES+group*2,(short)ceiling);
                touched.set(group);
            }
            header.putShort(i*2,(short)p.floor);
            int remaining = p.count;
            for (int g : p.groups) {
                int base = (instancesAt-HEADER)/4+g*GROUP*(INSTANCE/4);
                header.putInt(base).putInt((p.x&4095) | ((p.z&4095)<<12) | (Math.min(GROUP,remaining)-1)<<24);
                remaining -= GROUP;
            }
        }
        upload.accept(0,header.flip());
    }
}
