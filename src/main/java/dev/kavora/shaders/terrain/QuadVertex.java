package dev.kavora.shaders.terrain;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import dev.kavora.shaders.vk.SceneSpec.Attribute;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkMeshFormats;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexType;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.impl.CompactChunkVertex;
import org.lwjgl.system.MemoryUtil;

/** Keep the native encoder (including mod hooks) and append one normalized UV pair. */
public final class QuadVertex implements ChunkVertexType {
    public static final QuadVertex INSTANCE=new QuadVertex();
    private final VertexFormat format;

    private QuadVertex() {
        var builder=VertexFormat.builder(0);
        for (var element:ChunkMeshFormats.COMPACT.getVertexFormat().getElements())
            builder.addAttribute(element.name(),element.format());
        format=builder.addAttribute(Attribute.QuadMidUV.name(),GpuFormat.RG16_UNORM).build();
    }

    @Override public VertexFormat getVertexFormat() { return format; }

    @Override public ChunkVertexEncoder getEncoder() {
        var nativeEncoder=ChunkMeshFormats.COMPACT.getEncoder();
        int stride=format.getVertexSize();
        return (base,material,vertices,section) -> {
            float u=0, v=0;
            for (var vertex:vertices) {
                u+=vertex.u;
                v+=vertex.v;
            }
            int center=unorm(u*.25f) | (unorm(v*.25f)<<16);
            nativeEncoder.write(base,material,vertices,section);
            // Expand in reverse order so each write stays behind the unread source.
            for (int i=3;i>0;i--) {
                long src=base+(long)i*CompactChunkVertex.STRIDE, dst=base+(long)i*stride;
                for (int k=CompactChunkVertex.STRIDE-Integer.BYTES;k>=0;k-=Integer.BYTES)
                    MemoryUtil.memPutInt(dst+k,MemoryUtil.memGetInt(src+k));
                MemoryUtil.memPutInt(dst+CompactChunkVertex.STRIDE,center);
            }
            MemoryUtil.memPutInt(base+CompactChunkVertex.STRIDE,center);
            return base+4L*stride;
        };
    }

    private static int unorm(float x) {
        return Math.clamp(Math.round(x*65535f),0,65535);
    }
}
