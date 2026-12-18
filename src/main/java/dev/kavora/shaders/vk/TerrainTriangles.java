package dev.kavora.shaders.vk;

import dev.kavora.shaders.terrain.TerrainGeometry.Mesh;
import dev.kavora.shaders.vk.TrianglePlan.Intersection;
import dev.kavora.shaders.vk.TrianglePlan.Payload;

import java.nio.ByteBuffer;

/** Partition once, then write positions and the requested hit payload
 * directly into the transient build allocation, in primitive ID order. */
final class TerrainTriangles {
    private static final int[] TRIANGLES={0,1,2,2,3,0};
    private final Mesh mesh;
    private final TrianglePlan plan;
    private final int[] order;
    private final int opaque, count;

    TerrainTriangles(Mesh mesh,TrianglePlan plan,Intersection[][] table) {
        this.mesh=mesh;
        this.plan=plan;
        order=new int[mesh.quads()];
        int front=0,back=order.length;
        for (int i=0;i<order.length;i++) {
            var group=table[layer(i)][tag(i)];
            if (group==Intersection.opaque) order[front++]=i;
            else if (group==Intersection.candidate) order[--back]=i;
        }
        opaque=front;
        count=front+(order.length-back);
        System.arraycopy(order,back,order,front,count-front);
        // Restore source order within the second partition.
        for (int i=front,j=count-1;i<j;i++,j--) {
            int t=order[i];
            order[i]=order[j];
            order[j]=t;
        }
    }

    private int layer(int q) { return q<mesh.solid()?0:q<mesh.solid()+mesh.cutout()?1:2; }
    private int tag(int q) { return (mesh.vertices()[20*q+4]>>>19)&31; }
    int count() { return count; }
    int opaque() { return opaque; }
    int vertexBytes() { return Math.multiplyExact(count,72); }
    int payloadBytes() {
        int quads=switch (plan.payload()) {
            case none -> 0;
            case candidates -> count-opaque;
            case all -> count;
        };
        return Math.multiplyExact(quads,plan.stride()*4);
    }

    void vertices(ByteBuffer dst) {
        int[] data=mesh.vertices();
        for (int i=0;i<count;i++) for (int index:TRIANGLES) {
            int at=20*order[i]+5*index;
            int hi=data[at],lo=data[at+1];
            for (int shift=0;shift<30;shift+=10) {
                int component=((hi>>>shift&1023)<<10)|(lo>>>shift&1023);
                dst.putFloat(component*(32f/1048576f)-8f);
            }
        }
    }

    void payload(ByteBuffer dst) {
        int[] data=mesh.vertices();
        int first=plan.payload()==Payload.all ? 0 : opaque;
        for (int i=first;i<count;i++) {
            int q=order[i];
            dst.putInt(tag(q)|(layer(q)<<8));
            for (var field:plan.attributes()) for (int v=0;v<4;v++) {
                int at=20*q+v*5;
                switch (field) {
                    case position -> dst.putInt(data[at]).putInt(data[at+1]);
                    case color -> dst.putInt(data[at+2]);
                    case uv -> dst.putInt(data[at+3]);
                    case light -> dst.putInt(data[at+4]&65535);
                }
            }
        }
    }
}
