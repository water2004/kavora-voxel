package dev.voxel.world;

import dev.voxel.settings.VideoSettings;
import dev.voxel.settings.VideoOption;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.*;
import java.util.function.BiConsumer;
import org.joml.Matrix4fc;

/** Sparse GPU window. A tagged directory addresses one relocatable 3D tree per observed chunk. */
public final class DistantWindow implements DistantTerrain.Sink {
    public static final boolean ENABLED=VideoSettings.startup().on(VideoOption.HORIZON);
    private static final int HEADER=32+256*16; // ring, footprint and 256 region bounds
    private static final int DATA=HEADER+65536*16; // absolute XZ, generation, page address
    private static int generation;

    private static final class Page {
        final int x,z,base,bytes,minSection;
        final byte[] levels;
        boolean requested;
        Page(int x,int z,int base,int bytes,int minSection,byte[] levels) {
            this.x=x; this.z=z; this.base=base; this.bytes=bytes;
            this.minSection=minSection; this.levels=levels;
        }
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
    private int lastX,lastY,lastZ;
    private double range,lastRange;
    private boolean initialized,dirty;
    private long pages;
    private final TreeSet<Page> resident=new TreeSet<>(Comparator
            .comparingLong((Page p)->distance(p.x,p.z))
            .thenComparingInt(p->p.z).thenComparingInt(p->p.x));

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
        long dx=x-centerX,dz=z-centerZ;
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
        Arrays.fill(table,null);
        heap.clear();
        for (int i=0;i<256;i++) regions.put(11+4*i,0);
    }

    private static boolean inside(int x,int z,int cx,int cz) {
        return x>=cx-128 && x<cx+128 && z>=cz-128 && z<cz+128;
    }

    private void move(int x,int z) {
        if (initialized && centerX==x && centerZ==z) return;
        boolean jump=!initialized || Math.abs(x-centerX)>=128 || Math.abs(z-centerZ)>=128;
        if (jump) {
            if (initialized) reset();
            archive.cancelRequests();
        }
        int oldX=centerX,oldZ=centerZ;
        Page[] prior=resident.toArray(Page[]::new);
        resident.clear();
        centerX=x; centerZ=z;
        for (var p : prior) {
            if (inside(p.x,p.z,x,z)) resident.add(p);
            else release(p,true);
        }
        // Request only new strips, starting with the nearest regions.
        for (int radius=1;radius<=8;radius++) {
            for (int dx=-radius;dx<radius;dx++) for (int dz=-radius;dz<radius;dz++) {
                if (dx> -radius && dx<radius-1 && dz> -radius && dz<radius-1) continue;
                int rx=(x>>4)+dx,rz=(z>>4)+dz;
                if (jump || !inside(rx*16,rz*16,oldX,oldZ)) archive.requestRegion(rx,rz);
            }
        }
        initialized=dirty=true;
    }

    // The smallest retained octant spans about a pixel at its nearest
    // possible point. A section of slack delays demotion while moving.
    private int level(int x,int y,int z,int previous) {
        double dx=Math.max(0,Math.abs(x*16+8.-camX)-8);
        double dy=Math.max(0,Math.abs(y*16+8.-camY)-8);
        double dz=Math.max(0,Math.abs(z*16+8.-camZ)-8);
        double d=Math.sqrt(dx*dx+dy*dy+dz*dz);
        int lod=0;
        while (lod<3 && d>range*(1<<lod)+(previous>=0 && previous<=lod ? 16 : 0)) lod++;
        return lod;
    }

    private void refine() {
        if (camX>>4==lastX && camY>>4==lastY && camZ>>4==lastZ && Math.abs(range-lastRange)<1) return;
        lastX=camX>>4; lastY=camY>>4; lastZ=camZ>>4; lastRange=range;
        for (var p : resident) {
            if (p.requested) continue;
            for (int i=0;i<p.levels.length;i++) {
                int lod=p.levels[i];
                if (lod<0 || level(p.x,p.minSection+i,p.z,lod)==lod) continue;
                p.requested=archive.request(p.x,p.z);
                break;
            }
        }
    }

    public void update(VoxelWorld local,int x,int y,int z,int height,Matrix4fc vp) {
        camX=x; camY=y; camZ=z;
        range=height*.5*Math.sqrt(vp.m01()*vp.m01()+vp.m11()*vp.m11()+vp.m21()*vp.m21());
        int cx=((x+128)>>8)<<4,cz=((z+128)>>8)<<4;
        move(cx,cz);
        refine();
        archive.pump(local,x,z,this);
        move(cx,cz);
        if (!dirty) return;
        regions.put(0,cx).put(1,cz).put(2,id).put(3,top);
        regions.put(4,minX).put(5,minZ).put(6,maxX).put(7,maxZ);
        upload.accept(0,header.clear());
        dirty=false;
    }

    private void release(Page p,boolean evict) {
        int index=slot(p.x,p.z);
        table[index]=null;
        resident.remove(p);
        heap.release(p.base,p.bytes);
        if (evict) {
            upload.accept(HEADER+16*index,tag.clear().putLong(0).putLong(0).flip());
            if (archive.surfaces()!=null) archive.surfaces().remove(p.x,p.z);
            pages++;
        }
    }

    @Override public void chunk(int x,int z,DistantChunk volume,int[][] palette) {
        if (!inside(x,z,centerX,centerZ)) return;
        int index=slot(x,z);
        var old=table[index];
        byte[] levels=new byte[volume.sections.length];
        for (int i=0;i<levels.length;i++) {
            int before=old==null ? -1 : old.levels[i];
            levels[i]=(byte)(volume.sections[i]==null ? -1 : level(x,volume.minSection+i,z,before));
        }
        var data=scratch.build(volume,palette,levels);
        if (old!=null) release(old,false);
        int base;
        while ((base=heap.take(data.remaining()))<0) {
            // Reduce this page before displacing a closer resident. No
            // dangling pointer survives an unsuccessful replacement.
            if (scratch.minLevel<3) {
                for (int i=0;i<levels.length;i++) if (levels[i]==scratch.minLevel) levels[i]++;
                data=scratch.build(volume,palette,levels);
            } else if (!resident.isEmpty() && distance(x,z)<distance(resident.last().x,resident.last().z)) {
                release(resident.last(),true);
            } else {
                upload.accept(HEADER+16*index,tag.clear().putLong(0).putLong(0).flip());
                if (archive.surfaces()!=null) archive.surfaces().remove(x,z);
                return;
            }
        }
        var page=new Page(x,z,base,data.remaining(),volume.minSection,levels);
        resident.add(page);
        table[index]=page;
        upload.accept(DATA+base,data);
        upload.accept(HEADER+16*index,tag.clear().putInt(x).putInt(z).putInt(id).putInt(base/4).flip());
        if (archive.surfaces()!=null) archive.surfaces().observe(x,z,volume);

        int rx=x>>4, rz=z>>4, at=8+4*((rx&15)+(rz&15)*16);
        if (regions.get(at+3)==0 || regions.get(at)!=rx || regions.get(at+1)!=rz)
            regions.put(at,rx).put(at+1,rz).put(at+2,Short.MIN_VALUE).put(at+3,0);
        regions.put(at+2,Math.max(regions.get(at+2),scratch.top));
        regions.put(at+3,regions.get(at+3) | (1<<(((x>>2)&3)+(z&12))));
        minX=Math.min(minX,x); minZ=Math.min(minZ,z);
        maxX=Math.max(maxX,x+1); maxZ=Math.max(maxZ,z+1);
        top=Math.max(top,scratch.top);
        pages++;
        dirty=true;
    }

    public long uploadedPages() { return pages; }
}
