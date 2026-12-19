package dev.voxel.vk;

import dev.voxel.terrain.TerrainGeometry.Mesh;
import dev.voxel.vk.TrianglePlan.Intersection;

import java.nio.ByteBuffer;
import java.util.function.Consumer;

/** Vulkan's facing policy belongs to an instance. Keep two-sided blockers
 * and front-only transmitting surfaces in separate trees when both occur. */
final class TerrainTriangles {
    private static final int[] TRIANGLES={0,1,2,2,3,0};
    private final Mesh mesh;
    private final int[] order;
    private final Part blockers, transmitters;

    TerrainTriangles(Mesh mesh,Intersection[][] table) {
        this.mesh=mesh;
        int[] counts=new int[Intersection.values().length];
        for (int q=0;q<mesh.quads();q++) {
            var type=classify(q,table);
            if (type!=null) counts[type.ordinal()]++;
        }
        int solid=counts[Intersection.opaque.ordinal()], masked=counts[Intersection.cutout.ordinal()];
        int leaves=counts[Intersection.foliage.ordinal()], glass=counts[Intersection.glass.ordinal()];
        blockers=new Part(0,solid+masked,solid,0,false);
        transmitters=new Part(blockers.count,leaves+glass,0,leaves,true);
        order=new int[blockers.count+transmitters.count];
        int[] next=new int[counts.length];
        for (int i=1;i<next.length;i++) next[i]=next[i-1]+counts[i-1];
        for (int q=0;q<mesh.quads();q++) {
            var type=classify(q,table);
            if (type!=null) order[next[type.ordinal()]++]=q;
        }
    }

    private Intersection classify(int q,Intersection[][] table) {
        int layer=q<mesh.solid()?0:q<mesh.solid()+mesh.cutout()?1:2;
        return table[layer][(mesh.vertices()[20*q+4]>>>19)&31];
    }

    void forEach(Consumer<Part> consumer) {
        if (blockers.count>0) consumer.accept(blockers);
        if (transmitters.count>0) consumer.accept(transmitters);
    }

    final class Part {
        final int first, count, opaque, leaves;
        final boolean frontOnly;

        Part(int first,int count,int opaque,int leaves,boolean frontOnly) {
            this.first=first;
            this.count=count;
            this.opaque=opaque;
            this.leaves=leaves;
            this.frontOnly=frontOnly;
        }

        int vertexBytes() { return Math.multiplyExact(count,72); }
        int payloadBytes() { return Math.multiplyExact(count-opaque,16); }

        void vertices(ByteBuffer dst) {
            int[] data=mesh.vertices();
            for (int i=first;i<first+count;i++) for (int index:TRIANGLES) {
                int at=20*order[i]+5*index;
                int hi=data[at],lo=data[at+1];
                for (int shift=0;shift<30;shift+=10) {
                    int component=((hi>>>shift&1023)<<10)|(lo>>>shift&1023);
                    dst.putFloat(component*(32f/1048576f)-8f);
                }
            }
        }

        // Each tree has exactly one non-opaque geometry, so its local
        // primitive ID addresses a contiguous array of four packed UVs.
        void payload(ByteBuffer dst) {
            int[] data=mesh.vertices();
            for (int i=first+opaque;i<first+count;i++)
                for (int v=0;v<4;v++) dst.putInt(data[20*order[i]+5*v+3]);
        }
    }
}
