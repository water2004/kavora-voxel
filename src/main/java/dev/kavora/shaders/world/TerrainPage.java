package dev.kavora.shaders.world;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import static dev.kavora.shaders.world.TerrainSection.*;

/** Scratch for a relocatable GPU page. All offsets in the page are relative uint indices. */
final class TerrainPage {
    private ByteBuffer buffer=direct(4096);
    int top, bottom, minLevel;
    private int lights;
    private static ByteBuffer direct(int size) {
        return ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder());
    }

    private void reserve(int words) {
        if (buffer.remaining()<words*4)
            buffer=direct(Math.max(buffer.capacity()*2,buffer.position()+words*4)).put(buffer.flip());
    }

    // 8-word chunk header, then (root, palette, resident level) per section.
    // A level change uploads the new tree and its directory entry together.
    ByteBuffer build(DistantChunk volume,int[][] colors,byte[] levels) {
        int count=volume.sections.length;
        buffer.clear();
        reserve(8+3*count);
        top=Short.MIN_VALUE;
        bottom=Short.MAX_VALUE;
        minLevel=3;
        buffer.putInt(volume.minSection).putInt(count);
        for (int i=2;i<8+3*count;i++) buffer.putInt(0);
        for (int i=0;i<count;i++) {
            var s=volume.sections[i];
            if (s==null) continue;
            int y=(volume.minSection+i)*16, lod=levels[i];
            top=Math.max(top,y+16);
            bottom=Math.min(bottom,y);
            minLevel=Math.min(minLevel,lod);
            int n=s.lengths[lod];
            reserve(n+2*s.names.length);
            int at=(8+3*i)*4;
            buffer.putInt(at,buffer.position()/4);
            buffer.asIntBuffer().put(s.nodes,0,n);
            buffer.position(buffer.position()+4*n);
            buffer.putInt(at+4,buffer.position()/4);
            // Keep the liquid-only tree shortcut on ordinary mesh sections.
            // A window needs the optical walk even when its mesh is resident.
            int visibility=lod;
            for (int j=0;j<s.names.length;j++) {
                if (kind(s.flags[j])==GLASS) visibility|=1<<8;
                buffer.putInt(s.flags[j]).putInt(colors[i][j]);
            }
            buffer.putInt(at+8,visibility);
        }
        buffer.putInt(8,top).putInt(12,bottom).putInt(16,minLevel);
        lights=0;
        buffer.putInt(24,buffer.position()/4);
        for (int i=0;i<count;i++) {
            var s=volume.sections[i];
            if (s!=null && (s.nodes[0]&LIGHT)!=0)
                emit(s,colors[i],0,0,(volume.minSection+i)*16,0,4,levels[i]);
        }
        buffer.putInt(20,lights);
        buffer.putInt(28,buffer.position()/4);
        if (top>bottom) {
            int step=1<<minLevel;
            reserve(2*(256>>(2*minLevel)));
            for (int z=0;z<16;z+=step) for (int x=0;x<16;x+=step)
                project(volume,colors,x+step/2,z+step/2);
        }
        return buffer.flip();
    }

    private void emit(TerrainSection s,int[] colors,int at,int x,int y,int z,int level,int lod) {
        int node=s.nodes[at];
        if ((node&LIGHT)==0) return;
        if (child(node)==0 || level==lod) {
            if (kind(s.flags[node&ID])!=EMISSIVE) return;
            reserve(2);
            buffer.putInt(x | z<<4 | (y&4095)<<8 | level<<20).putInt(colors[node&ID]);
            lights++;
            return;
        }
        int h=1<<(level-1);
        for (int k=0;k<8;k++) emit(s,colors,child(node)*8-7+k,
                x+(k&1)*h,y+(k>>2)*h,z+((k>>1)&1)*h,level-1,lod);
    }

    // An auxiliary sky projection for ridge lighting and shallow water optics.
    // It never participates in the intersection or determines mesh coverage.
    private void project(DistantChunk volume,int[][] colors,int x,int z) {
        int sky=0, bed=Short.MIN_VALUE&65535;
        outer: for (int i=volume.sections.length-1;i>=0;i--) {
            var s=volume.sections[i];
            if (s==null) continue;
            for (int y=15;y>=0;y--) {
                int id=s.at(x,y,z), flags=s.flags[id], type=kind(flags);
                if (type==0) continue;
                int h=(volume.minSection+i)*16+y;
                if (sky==0) sky=((9*h+(flags&15))&65535) | type<<16;
                if (type!=WATER && type!=GLASS) {
                    bed=((h+1)&65535) | colors[i][id]<<16;
                    break outer;
                }
            }
        }
        buffer.putInt(sky).putInt(bed);
    }
}
