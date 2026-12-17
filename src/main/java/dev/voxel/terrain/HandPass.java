package dev.voxel.terrain;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.resources.Identifier;

import java.nio.ByteBuffer;
import java.util.IdentityHashMap;

/** First-person draws keep Minecraft's HUD depth buffer, projection and blending. */
public final class HandPass {
    private static final Identifier SHADER = Identifier.fromNamespaceAndPath("kavora-voxel", "hand");
    private final IdentityHashMap<RenderPipeline, RenderPipeline> variants = new IdentityHashMap<>();
    private GpuBufferSlice uniforms;
    private RenderPass rendering;

    public void begin() { uniforms = null; }

    public void prepare(ByteBuffer lights) {
        if (!lights.hasRemaining()) return;
        var device = RenderSystem.getDevice();
        uniforms = device.createCommandEncoder().transientMemory().uploadStaging(lights,
                device.getDeviceInfo().limits().minUniformOffsetAlignment(), GpuBuffer.USAGE_UNIFORM);
    }

    public void draw(RenderPass pass, Runnable features) {
        if (uniforms != null) rendering = pass;
        try {
            features.run();
        } finally {
            // The same prepared hand draws can target both frame images.
            // begin() retires this frame's uniforms.
            rendering = null;
        }
    }

    PreparedRenderType apply(PreparedRenderType type, RenderPass pass) {
        if (pass != rendering) return type;
        var p = type.pipeline();
        if (p != RenderPipelines.ITEM_CUTOUT && p != RenderPipelines.ITEM_TRANSLUCENT &&
                p != RenderPipelines.ENTITY_CUTOUT && p != RenderPipelines.ENTITY_CUTOUT_CULL &&
                p != RenderPipelines.ENTITY_SOLID && p != RenderPipelines.ENTITY_TRANSLUCENT) return type;
        pass.setUniform("HeldLights", uniforms);
        return new PreparedRenderType(type.name(), variants.computeIfAbsent(p, HandPass::variant), null,
                type.dynamicTransforms(), type.scissorState(), type.textures());
    }

    private static RenderPipeline variant(RenderPipeline source) {
        var builder = RenderPipeline.builder().withLocation(SHADER.withSuffix("/" + source.getLocation().getPath()))
                .withVertexShader(ActorPass.SOURCE).withFragmentShader(SHADER)
                .withVertexBinding(0, source.getVertexFormatBinding(0)).withPrimitiveTopology(source.getPrimitiveTopology())
                .withCull(source.isCull()).withColorTargetState(source.getColorTargetStates().getFirst())
                .withDepthStencilState(source.getDepthStencilState());
        for (var group : source.getBindGroupLayouts()) builder.withBindGroupLayout(group);
        builder.withBindGroupLayout(BindGroupLayout.builder().withUniform("HeldLights", UniformType.UNIFORM_BUFFER).build());
        String cutoff = source.getShaderDefines().values().get("ALPHA_CUTOUT");
        if (cutoff != null) builder.withShaderDefine("ALPHA_CUTOUT", Float.parseFloat(cutoff));
        if (source.getShaderDefines().flags().contains("NO_OVERLAY")) builder.withShaderDefine("NO_OVERLAY");
        return builder.build();
    }

    void reset() {
        uniforms = null;
        rendering = null;
        variants.clear();
    }
}
