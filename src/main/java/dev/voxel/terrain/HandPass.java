package dev.voxel.terrain;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.StagedVertexBuffer.ExecuteInfo;
import dev.voxel.vk.SceneSpec.Stage;
import net.minecraft.resources.Identifier;

import java.nio.ByteBuffer;
import java.util.IdentityHashMap;

/** First-person draws keep Minecraft's HUD depth buffer, projection and blending. */
public final class HandPass {
    private static final Identifier SHADER = SceneShaders.id(dev.voxel.vk.SceneSpec.Stage.hand);
    private final IdentityHashMap<RenderPipeline, RenderPipeline> variants = new IdentityHashMap<>();
    private GpuBufferSlice uniforms;
    private boolean enabled;
    private RenderPass rendering;

    public void begin() { uniforms = null; enabled=false; }

    public void prepare(ByteBuffer lights) {
        enabled=SceneShaders.enabled(dev.voxel.vk.SceneSpec.Stage.hand);
        if (!enabled || lights==null) return;
        var device = RenderSystem.getDevice();
        uniforms = device.createCommandEncoder().transientMemory().uploadStaging(lights,
                device.getDeviceInfo().limits().minUniformOffsetAlignment(), GpuBuffer.USAGE_UNIFORM);
    }

    public void draw(RenderPass pass, Runnable features) {
        if (enabled) rendering = pass;
        try {
            features.run();
        } finally {
            rendering = null;
        }
    }

    PreparedRenderType apply(PreparedRenderType type, ExecuteInfo info, RenderPass pass) {
        if (pass != rendering) return type;
        var p = type.pipeline();
        if (!DrawInputs.hand(p) || DrawInputs.base(type) == null) return type;
        var attributes=DynamicScene.attributes(Stage.hand);
        GpuBufferSlice objects=null;
        if (attributes!=null) {
            objects=attributes.get(info,p.getVertexFormatBinding(0));
            if (objects==null) return type;
            pass.setVertexBuffer(1,objects);
        }
        if (uniforms!=null) pass.setUniform("HeldLights", uniforms);
        return new PreparedRenderType(type.name(), variants.computeIfAbsent(p, this::variant), null,
                type.dynamicTransforms(), type.scissorState(), type.textures());
    }

    private RenderPipeline variant(RenderPipeline source) {
        var builder = RenderPipeline.builder().withLocation(SHADER.withSuffix("/" + source.getLocation().getPath()))
                .withVertexShader(SHADER).withFragmentShader(SHADER)
                .withVertexBinding(0, source.getVertexFormatBinding(0)).withPrimitiveTopology(source.getPrimitiveTopology())
                .withCull(source.isCull()).withColorTargetState(source.getColorTargetStates().getFirst())
                .withDepthStencilState(source.getDepthStencilState());
        for (var group : source.getBindGroupLayouts()) builder.withBindGroupLayout(group);
        var attributes=DynamicScene.attributes(Stage.hand);
        if (attributes!=null) builder.withVertexBinding(1,attributes.format);
        if (uniforms!=null) builder.withBindGroupLayout(BindGroupLayout.builder().withUniform("HeldLights", UniformType.UNIFORM_BUFFER).build());
        String cutoff = source.getShaderDefines().values().get("ALPHA_CUTOUT");
        if (cutoff != null) builder.withShaderDefine("ALPHA_CUTOUT", Float.parseFloat(cutoff));
        if (source.getShaderDefines().flags().contains("NO_OVERLAY")) builder.withShaderDefine("NO_OVERLAY");
        return builder.build();
    }

    void reset() {
        begin();
        rendering = null;
        variants.clear();
    }
}
