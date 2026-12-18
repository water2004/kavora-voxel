package dev.kavora.shaders.world;

import dev.kavora.shaders.settings.VideoSettings;
import dev.kavora.shaders.settings.VideoOption;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.*;
import java.util.function.BiConsumer;
import org.joml.Matrix4fc;

/** Sparse GPU window. A tagged directory addresses one relocatable 3D tree per observed chunk. */
public final class DistantWindow implements DistantTerrain.Sink {
    public static final boolean ENABLED=VideoSettings.startup().on(VideoOption.HORIZON);
    public static final int DIAMETER=256;
    private static final int REGION=16, MAX_REGIONS=DIAMETER/(2*REGION);
    private static final int HEADER=48+256*16; // ring, footprint and 256 region bounds
    private static final int DATA=HEADER+65536*16; // absolute XZ, generation, page address
    private static int generation;

    private record Span(int start,int bytes) {}

    // Keep a coarse tree resident. A fine allocation is optional and can
    // disappear without an archive read, a hole or a change of ownership.
    private static final class Page {
        final int x,z,minSection;
        final Span cover;
        final byte[] levels;
        Span detail;
        boolean requested;
        Page(int x,int z,int minSection,Span cover,byte[] levels) {
            this.x=x; this.z=z; this.minSection=minSection;
            this.cover=cover; this.levels=levels;
        }
        Span visible() { return detail==null ? cover : detail; }
    }

    private final DistantTerrain archive;
    private final BiConsumer<Integer,ByteBuffer> upload;
    private final ByteBuffer header=direct(HEADER), tag=direct(16);
    private final IntBuffer regions=header.asIntBuffer();
    private final TerrainHeap heap;
    private final TerrainPage scratch=new TerrainPage();
    private final Page[] table=new Page[65536];
    private int id,centerX,centerZ,camX,camY,camZ;
    private int minX,minZ,maxX,maxZ,top;
    private int lastX,lastY,lastZ,extent,viewRadius;
    // Only known, displaced pages can be missing inside a previously
    // requested region. Retry these as the camera approaches, never empty disk slots.
    private final Set<Long> displaced=new HashSet<>();
    private double range,lastRange;
    private boolean initialized,dirty,pressure;
    private long pages,demotions,evictions;
    private int rankX,rankZ;
    private final Comparator<Page> priority=Comparator.comparingLong((Page p)->distance(p.x,p.z))
            .thenComparingInt(p->p.z).thenComparingInt(p->p.x);
    private final Set<Page> resident=new HashSet<>();
    private final TreeSet<Page> refined=new TreeSet<>(priority);

    public DistantWindow(DistantTerrain archive,BiConsumer<Integer,ByteBuffer> upload,int bytes) {
        this.archive=archive;
        this.upload=upload;
        heap=new TerrainHeap(bytes-DATA);
        reset();
    }

    private static ByteBuffer direct(int n) {
        return ByteBuffer.allocateDirect(n).order(ByteOrder.nativeOrder());
    }

    private static int slot(int x,int z) { return (x&255)+((z&255)<<8); }

    private long distance(int x,int z) {
        long dx=x-rankX,dz=z-rankZ;
        return dx*dx+dz*dz;
    }

    public static void invalidate(BiConsumer<Integer,ByteBuffer> upload) {
        upload.accept(0,direct(HEADER));
    }

    @Override public void reset() {
        id=++generation;
        initialized=false;
        dirty=true;
        minX=minZ=Integer.MAX_VALUE;
        maxX=maxZ=Integer.MIN_VALUE;
        top=Short.MIN_VALUE;
        resident.clear();
        displaced.clear();
        refined.clear();
        pressure=false;
        Arrays.fill(table,null);
        heap.clear();
        for (int i=0;i<256;i++) regions.put(15+4*i,0);
    }

    private static boolean inside(int x,int z,int cx,int cz,int extent) {
        return x>=cx-extent && x<cx+extent && z>=cz-extent && z<cz+extent;
    }

    private void move(int x,int z,int radius) {
        if (initialized && centerX==x && centerZ==z && viewRadius==radius) return;
        // A region is the unit of archive I/O. Include the half-region
        // camera snap so the requested circle remains covered while walking.
        int rings=Math.min(MAX_REGIONS,Math.ceilDiv(radius+REGION/2,REGION));
        int oldX=centerX,oldZ=centerZ,oldExtent=extent;
        boolean jump=!initialized || Math.abs(x-oldX)>=oldExtent+rings*REGION
                || Math.abs(z-oldZ)>=oldExtent+rings*REGION;
        if (jump) {
            if (initialized) reset();
            archive.cancelRequests();
        }
        centerX=x; centerZ=z;
        extent=rings*REGION;
        viewRadius=radius;
        for (var p:resident.toArray(Page[]::new)) if (!inside(p.x,p.z,x,z,extent)) release(p);
        lastRange=-1;
        displaced.removeIf(k -> !inside(DistantStore.x(k),DistantStore.z(k),x,z,extent));
        for (int ring=1;ring<=rings;ring++) {
            for (int dx=-ring;dx<ring;dx++) for (int dz=-ring;dz<ring;dz++) {
                if (dx> -ring && dx<ring-1 && dz> -ring && dz<ring-1) continue;
                int rx=(x>>4)+dx,rz=(z>>4)+dz;
                if (jump || !inside(rx*REGION,rz*REGION,oldX,oldZ,oldExtent)) archive.requestRegion(rx,rz);
            }
        }
        initialized=dirty=true;
    }

    // The smallest retained octant spans about a pixel at its nearest
    // possible point. Merge only below half the split area.
    private int level(int x,int y,int z,int previous) {
        double dx=Math.max(0,Math.abs(x*16+8.-camX)-8);
        double dy=Math.max(0,Math.abs(y*16+8.-camY)-8);
        double dz=Math.max(0,Math.abs(z*16+8.-camZ)-8);
        double d2=dx*dx+dy*dy+dz*dz;
        int lod=0;
        while (lod<3 && d2>range*range*(1<<(2*lod))*(previous>=0 && previous<=lod ? 2 : 1)) lod++;
        return lod;
    }

    private void refine() {
        if (camX>>4==lastX && camY>>4==lastY && camZ>>4==lastZ && Math.abs(range-lastRange)<1) return;
        lastX=camX>>4; lastY=camY>>4; lastZ=camZ>>4; lastRange=range;
        if (rankX!=lastX || rankZ!=lastZ) {
            // Change comparator origin only while the index is empty.
            var active=refined.toArray(Page[]::new);
            refined.clear();
            rankX=lastX; rankZ=lastZ;
            Collections.addAll(refined,active);
        }
        if (!displaced.isEmpty() && !resident.isEmpty()) {
            var far=Collections.max(resident,priority);
            displaced.removeIf(k -> {
                int x=DistantStore.x(k),z=DistantStore.z(k);
                return distance(x,z)<distance(far.x,far.z) && archive.request(x,z);
            });
        }
        for (var p : resident) {
            if (p.requested || (p.detail==null && !canRefine(p))) continue;
            for (int i=0;i<p.levels.length;i++) {
                int lod=p.levels[i];
                if (lod<0 || level(p.x,p.minSection+i,p.z,lod)==lod) continue;
                p.requested=archive.request(p.x,p.z);
                break;
            }
        }
    }

    private boolean canRefine(Page p) {
        return !pressure || refined.isEmpty() || priority.compare(p,refined.last())<0;
    }

    public void update(VoxelWorld local,int x,int y,int z,int width,int height,Matrix4fc vp) {
        camX=x; camY=y; camZ=z;
        double fx=width*Math.sqrt(vp.m00()*vp.m00()+vp.m10()*vp.m10()+vp.m20()*vp.m20());
        double fy=height*Math.sqrt(vp.m01()*vp.m01()+vp.m11()*vp.m11()+vp.m21()*vp.m21());
        range=.5*Math.max(fx,fy);
        int cx=((x+128)>>8)<<4,cz=((z+128)>>8)<<4;
        int radius=VideoSettings.current().get(VideoOption.LOD_DISTANCE);
        move(cx,cz,radius);
        refine();
        archive.pump(local,x,z,this);
        move(cx,cz,radius);
        if (!dirty) return;
        regions.put(0,cx).put(1,cz).put(2,id).put(3,top);
        regions.put(4,minX).put(5,minZ).put(6,maxX).put(7,maxZ);
        regions.put(8,viewRadius*16).put(9,extent);
        upload.accept(0,header.clear());
        dirty=false;
    }

    private void free(Span span) {
        if (span!=null) heap.release(span.start,span.bytes);
    }

    private void publish(Page p) {
        upload.accept(HEADER+16*slot(p.x,p.z),tag.clear().putInt(p.x).putInt(p.z).putInt(id).putInt(p.visible().start/4).flip());
        pages++;
    }

    private void release(Page p) {
        int index=slot(p.x,p.z);
        table[index]=null;
        resident.remove(p);
        if (p.detail!=null) refined.remove(p);
        free(p.detail);
        free(p.cover);
        upload.accept(HEADER+16*index,tag.clear().putLong(0).putLong(0).flip());
        if (archive.surfaces()!=null) archive.surfaces().remove(p.x,p.z);
        pressure=false;
    }

    private static void coarse(byte[] levels) {
        for (int i=0;i<levels.length;i++) if (levels[i]>=0) levels[i]=3;
    }

    private void demote(Page p) {
        free(p.detail);
        p.detail=null;
        coarse(p.levels);
        publish(p);
        demotions++;
    }

    // Never evict coverage for detail. Even during a replacement, the
    // directory switches only after the new payload is staged.
    private Span stage(ByteBuffer data,Span reuse,int x,int z,boolean cover) {
        int bytes=data.remaining(),start;
        if (reuse!=null && reuse.bytes>=bytes) {
            start=reuse.start;
            if (reuse.bytes>bytes) heap.release(start+bytes,reuse.bytes-bytes);
        } else {
            while ((start=cover ? heap.takeCover(bytes) : heap.take(bytes))<0) {
                pressure=true;
                if (!refined.isEmpty()) {
                    var far=refined.last();
                    if (!cover && distance(x,z)>=distance(far.x,far.z)) return null;
                    demote(refined.pollLast());
                } else {
                    if (!cover || resident.isEmpty()) return null;
                    var far=Collections.max(resident,priority);
                    if (distance(x,z)>=distance(far.x,far.z)) return null;
                    displaced.add(DistantStore.key(far.x,far.z));
                    release(far);
                    evictions++;
                }
            }
            free(reuse);
        }
        upload.accept(DATA+start,data);
        return new Span(start,bytes);
    }

    @Override public void chunk(int x,int z,DistantChunk volume,int[][] palette) {
        if (!inside(x,z,centerX,centerZ,extent)) return;
        long key=DistantStore.key(x,z);
        int index=slot(x,z);
        var old=table[index];
        byte[] levels=new byte[volume.sections.length];
        for (int i=0;i<levels.length;i++) levels[i]=(byte)(volume.sections[i]==null ? -1 : 3);
        var base=scratch.build(volume,palette,levels);
        Span cover=stage(base,old==null?null:old.cover,x,z,true);
        if (cover==null) {
            if (old==null) displaced.add(key);
            else old.requested=false;
            return;
        }
        displaced.remove(key);
        Span prior=null;
        if (old!=null) {
            resident.remove(old);
            if (refined.remove(old)) prior=old.detail;
        }
        var page=new Page(x,z,volume.minSection,cover,levels);
        boolean fine=false;
        for (int i=0;i<levels.length;i++) if (levels[i]>=0) {
            int before=old==null ? -1 : old.levels[i];
            levels[i]=(byte)level(x,volume.minSection+i,z,before);
            fine|=levels[i]<3;
        }
        if (fine && (prior!=null || canRefine(page))) {
            page.detail=stage(scratch.build(volume,palette,levels),prior,x,z,false);
        }
        if (page.detail==null) {
            free(prior);
            coarse(levels);
        } else refined.add(page);
        resident.add(page);
        table[index]=page;
        publish(page);
        if (archive.surfaces()!=null) archive.surfaces().observe(x,z,volume);

        int rx=x>>4, rz=z>>4, at=12+4*((rx&15)+(rz&15)*16);
        if (regions.get(at+3)==0 || regions.get(at)!=rx || regions.get(at+1)!=rz)
            regions.put(at,rx).put(at+1,rz).put(at+2,Short.MIN_VALUE).put(at+3,0);
        regions.put(at+2,Math.max(regions.get(at+2),scratch.top));
        regions.put(at+3,regions.get(at+3) | (1<<(((x>>2)&3)+(z&12))));
        minX=Math.min(minX,x); minZ=Math.min(minZ,z);
        maxX=Math.max(maxX,x+1); maxZ=Math.max(maxZ,z+1);
        top=Math.max(top,scratch.top);
        dirty=true;
    }

    public String residency() {
        return resident.size()+" resident, "+refined.size()+" detailed, "+pages+" published, "+
                demotions+" demotions, "+evictions+" evictions, "+displaced.size()+" missing";
    }
}
