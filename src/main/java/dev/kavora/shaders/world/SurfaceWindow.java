package dev.kavora.shaders.world;

import dev.kavora.shaders.settings.VideoSettings;
import dev.kavora.shaders.settings.VideoOption;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.function.BiConsumer;
import org.joml.Matrix4fc;

import static dev.kavora.shaders.world.DistantStore.*;

/** Independent model residency per 16³ section. Only submitted sections mask voxel hits. */
public final class SurfaceWindow {
    static final int GROUP=256, INSTANCE=12;
    private int detail,lodRadius;
    private final int headerBytes, maskStride, instancesAt;
    final int bytes;
    private static final int UNKNOWN=0, ABSENT=1, READY=2;
    private static final class Stack {
        final int x,z,minSection;
        final BitSet[] sides=new BitSet[4];
        final Page[] slices;
        boolean requested;
        Stack(int x,int z,DistantChunk chunk) {
            this.x=x; this.z=z;
            minSection=chunk.minSection;
            slices=new Page[chunk.sections.length];
        }
    }
    private static final class Page {
        final Stack owner;
        final int layer;
        int state,count,stamp,priority,wanted;
        float score;
        int[] groups;
        Page(Stack owner,int layer) { this.owner=owner; this.layer=layer; }
    }

    private final DistantArchive archive;
    private final Stack[] pages=new Stack[65536];
    private final ArrayList<Page> order=new ArrayList<>();
    private final LinkedHashSet<Page> resident=new LinkedHashSet<>();
    private final BitSet allocated=new BitSet();
    private final ByteBuffer header;
    private final BiConsumer<Integer,ByteBuffer> upload;
    private SurfaceModels models;
    private SurfaceRecord work;
    private Stack building;
    private int slice,stamp,used,drawGroups;
    private boolean started,changed,waiting,dirty;
    private final org.joml.Matrix4f rankedView=new org.joml.Matrix4f();
    private int lastX,lastY,lastZ,lastHeight,lastRadius;

    static int minimumBytes(int sections) {
        return 8+65536*4*Math.ceilDiv(sections,32)+8+GROUP*INSTANCE+SurfaceModels.STRIDE;
    }

    SurfaceWindow(DistantArchive archive,BiConsumer<Integer,ByteBuffer> upload,int bytes,int sections) {
        this.bytes=bytes;
        maskStride=Math.ceilDiv(sections,32);
        headerBytes=8+65536*4*maskStride;
        int groups=(bytes-headerBytes)/(GROUP*INSTANCE+8);
        instancesAt=headerBytes+groups*8;
        header=SurfaceModels.direct(instancesAt);
        this.archive=archive;
        this.upload=upload;
    }

    int available() { return bytes-instancesAt; }

    private int capacity() { return (available()-models.templateBytes())/(GROUP*INSTANCE); }

    void reset(DistantModels source) {
        archive.cancelSurfaces();
        Arrays.fill(pages,null);
        order.clear();
        resident.clear();
        allocated.clear();
        building=null;
        work=null;
        used=drawGroups=0;
        models=new SurfaceModels(source,this);
        changed=true;
    }

    private static int index(int x,int z) { return (x&255) | (z&255)<<8; }

    private void discard(Page p) {
        if (p.groups!=null) {
            for (int g:p.groups) allocated.clear(g);
            used-=p.groups.length;
            p.groups=null;
            resident.remove(p);
            changed=true;
        }
        p.state=UNKNOWN;
        dirty=true;
    }

    void invalidate(int x,int z) {
        var s=pages[index(x,z)];
        if (s==null || s.x!=x || s.z!=z) return;
        if (s==building) {
            building=null;
            work=null;
        }
        s.requested=false;
        for (var p:s.slices) if (p!=null) {
            discard(p);
            p.count=0;
        }
    }

    void remove(int x,int z) {
        int i=index(x,z);
        var p=pages[i];
        if (p==null || p.x!=x || p.z!=z) return;
        invalidate(x,z);
        pages[i]=null;
        for (int edge=0;edge<4;edge++) invalidateNeighbor(x,z,edge);
    }

    private void invalidateNeighbor(int x,int z,int edge) {
        int sign=2*(edge&1)-1;
        if (edge<2) invalidate(x+sign,z);
        else invalidate(x,z+sign);
    }

    boolean solid(int x,int z,int edge,int y) {
        var p=pages[index(x,z)];
        if (p==null || p.x!=x || p.z!=z) return false;
        int row=y-16*p.minSection;
        return row>=0 && p.sides[edge>>4].get(row*16+(edge&15));
    }

    // Keep only the four seam masks. An opening on any floor can
    // reveal a neighbour's face, even when its roof stays unchanged.
    void observe(int x,int z,DistantChunk volume) {
        int i=index(x,z);
        var p=pages[i];
        if (p==null) pages[i]=p=new Stack(x,z,volume);
        for (int layer=0;layer<p.slices.length;layer++) {
            if (volume.sections[layer]==null) {
                if (p.slices[layer]!=null) discard(p.slices[layer]);
                p.slices[layer]=null;
            } else if (p.slices[layer]==null) {
                p.slices[layer]=new Page(p,layer);
                dirty=true;
            }
        }
        for (int edge=0;edge<4;edge++) {
            var mask=new BitSet();
            int boundary=(edge&1)*15;
            for (int j=0;j<volume.sections.length;j++) {
                var section=volume.sections[j];
                if (section==null) continue;
                for (int y=0;y<16;y++) for (int a=0;a<16;a++) {
                    int id=edge<2 ? section.at(boundary,y,a) : section.at(a,y,boundary);
                    if ((section.flags[id]&TerrainSection.OPAQUE)!=0) mask.set((j*16+y)*16+a);
                }
            }
            if (!mask.equals(p.sides[edge])) {
                p.sides[edge]=mask;
                invalidateNeighbor(x,z,edge);
            }
        }
    }

    private static float length(float x,float y,float z) {
        return (float)Math.sqrt(x*x+y*y+z*z);
    }

    // Clip each section against the real projection, including an allowance
    // for cutouts that extend beyond the section and subpixel camera jitter.
    private void rank(int x,int y,int z,int radius,int height,Matrix4fc m) {
        order.clear();
        float focal=length(m.m01(),m.m11(),m.m21());
        float range=height*.5f*focal*VideoSettings.current().scale(VideoOption.MODEL_DETAIL);
        float pad=9, guard=1.12f;
        float depthPad=pad*(Math.abs(m.m03())+Math.abs(m.m13())+Math.abs(m.m23()));
        float ex=pad*(Math.abs(m.m00())+Math.abs(m.m10())+Math.abs(m.m20()));
        float ey=pad*(Math.abs(m.m01())+Math.abs(m.m11())+Math.abs(m.m21()));
        for (var s:pages) {
            if (s==null) continue;
            float dx=s.x*16+8-x, dz=s.z*16+8-z;
            if (dx*dx+dz*dz>(lodRadius+12f)*(lodRadius+12f)) continue;
            for (var p:s.slices) {
                if (p==null || p.state==ABSENT) continue;
                float dy=(s.minSection+p.layer)*16+8-y;
                float depth=dx*m.m03()+dy*m.m13()+dz*m.m23();
                float far=depth+depthPad;
                if (far<=0 || depth-depthPad>range+(p.state==READY ? 16 : 0)) continue;
                float u=Math.abs(dx*m.m00()+dy*m.m10()+dz*m.m20());
                float v=Math.abs(dx*m.m01()+dy*m.m11()+dz*m.m21());
                if (u>guard*far+ex || v>guard*far+ey) continue;
                float distance=length(dx,dy,dz);
                if (distance+pad*1.733f<radius-24) continue;
                p.score=distance+.31f*(Math.max(0,u-ex)+Math.max(0,v-ey))-(p.state==READY ? 16 : 0);
                order.add(p);
            }
        }
        order.sort(Comparator.comparingDouble(p->p.score));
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
                victim = resident.getLast();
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

    // One archive read can satisfy several sections. An obsolete request
    // never displaces the currently visible geometry after a camera turn.
    private void stream() {
        long deadline=System.nanoTime()+DistantTerrain.sliceNanos();
        do {
            if (building==null) {
                var next=archive.pollSurface();
                if (next==null) break;
                int x=x(next.getKey()),z=z(next.getKey());
                var s=pages[index(x,z)];
                if (s==null || s.x!=x || s.z!=z || !s.requested) continue;
                if (next.getValue()==SurfaceRecord.EMPTY) {
                    for (var p:s.slices) if (p!=null && p.state==UNKNOWN) p.state=ABSENT;
                    s.requested=false;
                    continue;
                }
                building=s;
                work=next.getValue();
                slice=s.slices.length-1;
                started=false;
                models.begin();
            }
            while (slice>=0) {
                var p=building.slices[slice];
                if (p!=null && p.state==UNKNOWN && p.wanted==stamp) {
                    if (!started) models.startSection(work.ranges()[slice+1]);
                    started=true;
                    if (!models.build(building.x,building.z,work,work.ranges()[slice],deadline)) return;
                    publish(p);
                }
                started=false;
                slice--;
                if (System.nanoTime()>=deadline) return;
            }
            building.requested=false;
            building=null;
            work=null;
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
        int reach=VideoSettings.current().get(VideoOption.LOD_DISTANCE)*16;
        if (!dirty && !changed && !waiting && reach==lodRadius && x==lastX && y==lastY && z==lastZ
                && lastHeight==height && lastRadius==radius && detail==VideoSettings.current().get(VideoOption.MODEL_DETAIL)
                && rankedView.equals(vp,.004f)) return;
        lodRadius=reach;
        detail=VideoSettings.current().get(VideoOption.MODEL_DETAIL);
        dirty = false;
        rankedView.set(vp);
        lastX=x; lastY=y; lastZ=z; lastHeight=height; lastRadius=radius;
        rank(x,y,z,radius,height,vp);
        stamp++;
        int total=0, budget=capacity();
        boolean room=true;
        waiting=false;
        int priority=0;
        for (var p:order) {
            p.priority=priority++;
            int cost=Math.ceilDiv(p.count,GROUP);
            if (cost>budget) continue;
            budget-=cost;
            p.wanted=stamp;
            var s=p.owner;
            if (p.state!=READY) {
                waiting=true;
                if (!s.requested && room) {
                    long k=key(s.x,s.z);
                    if (archive.modifying(k)) continue;
                    room=archive.requestSurface(k);
                    s.requested=room;
                }
                continue;
            }
            if (p.stamp!=stamp-1) changed=true;
            p.stamp=stamp;
            total+=p.groups.length;
            resident.addLast(p);
        }
        if (!changed && total==drawGroups) return;
        changed=false;
        drawGroups=total;
        if (total==0) return;
        header.clear().putInt(headerBytes/4).putInt(maskStride);
        for (int i=8;i<headerBytes;i+=8) header.putLong(0);
        for (var p:order) {
            if (p.stamp!=stamp) continue;
            var s=p.owner;
            int word=8+4*(index(s.x,s.z)*maskStride+(p.layer>>5));
            header.putInt(word,header.getInt(word) | (1<<(p.layer&31)));
            int remaining=p.count;
            for (int g:p.groups) {
                int base=instancesAt/4+g*GROUP*(INSTANCE/4);
                header.putInt(base).putInt((s.x&4095) | ((s.z&4095)<<12) | (Math.min(GROUP,remaining)-1)<<24);
                remaining-=GROUP;
            }
        }
        upload.accept(0,header.flip());
    }
}
