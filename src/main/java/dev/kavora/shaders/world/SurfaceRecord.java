package dev.kavora.shaders.world;

import java.util.ArrayList;
import java.util.Arrays;
import static dev.kavora.shaders.world.TerrainSection.*;

/** Transient mesh input derived on the archive worker from the published voxel tree. */
record SurfaceRecord(String[] names, int[] cells, int[] ids, int[] ranges, int weight) {
    static final SurfaceRecord EMPTY = new SurfaceRecord(new String[0],new int[0],new int[0],new int[0],96);

    static SurfaceRecord extract(DistantChunk volume) {
        var names=new ArrayList<String>();
        int[] cells=new int[2048], ids=new int[2048], sky=new int[256];
        Arrays.fill(sky,15);
        int[] ranges=new int[volume.sections.length+1];
        int count=0, bytes=112+4*ranges.length;
        int[] local=new int[4096];
        for (int layer=volume.sections.length-1; layer>=0; layer--) {
            ranges[layer+1]=count;
            var s=volume.sections[layer];
            if (s==null) continue;
            int[] index=new int[s.names.length];
            Arrays.fill(index,-1);
            for (int i=0; i<4096; i++) local[i]=s.at(i&15,i>>8,(i>>4)&15);
            for (int i=4095; i>=0; i--) {
                int id=local[i], flags=s.flags[id];
                // Glass is evaluated in transmission in front of the opaque
                // mesh. Writing even its border here would terminate the ray.
                if (id==0 || (flags&FLUID)!=0 || kind(flags)==GLASS) continue;
                int x=i&15,z=(i>>4)&15,y=i>>8, col=i&255;
                int light=sky[col];
                boolean solid=(flags&OPAQUE)!=0;
                if (solid) sky[col]=0;
                else if (kind(flags)==LEAVES) sky[col]=Math.max(0,light-3);
                int mask=0;
                if (y==0 ? open(volume,layer-1,x,15,z) : (s.flags[local[i-256]]&OPAQUE)==0) mask|=1;
                if (y==15 ? open(volume,layer+1,x,0,z) : (s.flags[local[i+256]]&OPAQUE)==0) mask|=2;
                if (z==0 || (s.flags[local[i-16]]&OPAQUE)==0) mask|=4;
                if (z==15 || (s.flags[local[i+16]]&OPAQUE)==0) mask|=8;
                if (x==0 || (s.flags[local[i-1]]&OPAQUE)==0) mask|=16;
                if (x==15 || (s.flags[local[i+1]]&OPAQUE)==0) mask|=32;
                if (solid && mask==0) continue;
                if (index[id]<0) {
                    index[id]=names.size();
                    names.add(s.names[id]);
                    bytes+=80+2*s.names[id].length();
                }
                if (count==cells.length) {
                    cells=Arrays.copyOf(cells,2*count);
                    ids=Arrays.copyOf(ids,2*count);
                }
                int blockY=(volume.minSection+layer)*16+y;
                cells[count]=col | (blockY&4095)<<8 | light<<20 | mask<<24;
                ids[count++]=index[id];
            }
        }
        ranges[0]=count;
        return count==0 ? EMPTY : new SurfaceRecord(names.toArray(String[]::new),
                Arrays.copyOf(cells,count),Arrays.copyOf(ids,count),ranges,bytes+count*8);
    }

    private static boolean open(DistantChunk volume,int layer,int x,int y,int z) {
        if (layer<0 || layer>=volume.sections.length) return true;
        var s=volume.sections[layer];
        return s==null || (s.flags[s.at(x,y,z)]&OPAQUE)==0;
    }
}
