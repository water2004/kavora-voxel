package dev.kavora.shaders.terrain;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import dev.kavora.shaders.mixin.MotionDrawAccess;
import dev.kavora.shaders.vk.SceneSpec.Attribute;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.BiConsumer;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.client.renderer.StagedVertexBuffer.Draw;
import net.minecraft.client.renderer.StagedVertexBuffer.ExecuteInfo;
import org.lwjgl.system.MemoryUtil;

/** Project selected fields of the same ActorDraw record onto the original
 * vertex ranges. Sorted indices and batching stay under game ownership. */
final class DrawAttributes {
    final VertexFormat format;
    private final int[] words, values;
    private final IdentityHashMap<GpuBuffer,Int2ObjectOpenHashMap<GpuBufferSlice>> streams=new IdentityHashMap<>();

    DrawAttributes(List<Attribute> attributes) {
        var builder=VertexFormat.builder(0);
        for (var field:attributes) builder.addAttribute(field.name(),
                field==Attribute.ObjectRef?GpuFormat.R32_UINT:GpuFormat.RGBA32_UINT);
        format=builder.build();
        words=new int[format.getVertexSize()/4];
        values=new int[words.length];
        int i=0;
        for (var field:attributes) {
            int first=switch(field) {
                case ObjectRef -> -1;
                case ObjectInfo -> 4;
                case ObjectKey -> 8;
                case ObjectMaterial -> 12;
                case QuadMidUV -> throw new IllegalArgumentException("Terrain attribute in object stream");
            };
            for (int j=0;j<(field==Attribute.ObjectRef?1:4);j++) words[i++]=first+j;
        }
    }

    void clear() { streams.clear(); }

    GpuBufferSlice get(ExecuteInfo info,VertexFormat source) {
        var draws=streams.get(info.vertexBuffer());
        return draws==null?null:draws.get(info.baseVertex()*source.getVertexSize());
    }

    private static int base(MotionDrawAccess d) {
        return d.voxel$vertexOffset()/d.voxel$format().getVertexSize();
    }

    // Minecraft's baseVertex is relative to each draw's stride. Reserve
    // padding only where it increases, even in a mixed-format vertex buffer.
    void upload(GpuDevice device,List<Draw> order,GpuBuffer vbo,BiConsumer<Draw,ByteBuffer> emit) {
        int size=0,stride=format.getVertexSize();
        for (var draw:order) {
            var d=(MotionDrawAccess)draw;
            if (d.voxel$vertexCount()>0) size=Math.addExact(Math.max(base(d),size),d.voxel$vertexCount());
        }
        if (size==0) return;
        var offsets=new Int2ObjectOpenHashMap<GpuBufferSlice>();
        var upload=device.createCommandEncoder().transientMemory();
        try (var mapped=upload.allocateStaging(Math.multiplyExact(size,stride),4,GpuBuffer.USAGE_VERTEX)) {
            var data=mapped.data();
            MemoryUtil.memSet(data,0);
            int cursor=0;
            for (var draw:order) {
                var d=(MotionDrawAccess)draw;
                if (d.voxel$vertexCount()==0) continue;
                int base=base(d);
                cursor=Math.max(base,cursor);
                offsets.put(d.voxel$vertexOffset(),mapped.slice().slice((cursor-base)*stride,(base+d.voxel$vertexCount())*stride));
                emit.accept(draw,data.slice(cursor*stride,d.voxel$vertexCount()*stride).order(ByteOrder.nativeOrder()));
                cursor+=d.voxel$vertexCount();
            }
            streams.put(vbo,offsets);
        }
    }

    void fill(ByteBuffer dest,int first,int count,int ref,ByteBuffer record) {
        for (int j=0;j<words.length;j++) values[j]=words[j]<0 ? ref : record.getInt(4*words[j]);
        dest.position(first*format.getVertexSize());
        for (int i=0;i<count;i++) for (int value:values) dest.putInt(value);
    }
}
