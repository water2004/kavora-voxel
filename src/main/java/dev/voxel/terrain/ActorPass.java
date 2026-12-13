package dev.voxel.terrain;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.StagedVertexBuffer.ExecuteInfo;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.resources.Identifier;

/** Render thread only. Scope to the level's solid feature pass after terrain capture. */
public final class ActorPass {
    public static final ActorPass INSTANCE = new ActorPass();
    private static final Identifier SOURCE = Identifier.fromNamespaceAndPath("voxelrenderer", "actor");
    private record Variant(RenderPipeline color, RenderPipeline data) {}
    private record Replay(PreparedRenderType type, ExecuteInfo info) {}
    private final IdentityHashMap<RenderPipeline, Variant> pipelines = new IdentityHashMap<>();
    private final ArrayList<Replay> replay = new ArrayList<>();
    public final ActorSun sun = new ActorSun();
    private RenderPass recording;

    private ActorPass() {}

    public static boolean eligible(RenderPipeline source) {
        return source == RenderPipelines.ENTITY_SOLID || source == RenderPipelines.ENTITY_SOLID_Z_OFFSET_FORWARD
                || source == RenderPipelines.ENTITY_CUTOUT || source == RenderPipelines.ENTITY_CUTOUT_CULL
                || source == RenderPipelines.ENTITY_CUTOUT_Z_OFFSET || source == RenderPipelines.ARMOR_CUTOUT_NO_CULL
                || source == RenderPipelines.ITEM_CUTOUT || source == RenderPipelines.SOLID_BLOCK
                || source == RenderPipelines.CUTOUT_BLOCK;
    }

    static RenderPipeline variant(RenderPipeline source, boolean data) {
        var input = source.getVertexFormatBinding(0);
        var name = SOURCE.withSuffix("/" + source.getLocation().getPath() + (data ? "_data" : "_color"));
        var b = RenderPipeline.builder().withLocation(name).withVertexShader(SOURCE).withFragmentShader(SOURCE)
                .withVertexBinding(0, input).withPrimitiveTopology(source.getPrimitiveTopology())
                .withCull(source.isCull()).withColorTargetState(ColorTargetState.DEFAULT)
                .withDepthStencilState(data ? new DepthStencilState(CompareOp.EQUAL, false) : source.getDepthStencilState());
        for (var group : source.getBindGroupLayouts()) b.withBindGroupLayout(group);
        String cutoff = source.getShaderDefines().values().get("ALPHA_CUTOUT");
        if (cutoff != null) b.withShaderDefine("ALPHA_CUTOUT", Float.parseFloat(cutoff));
        if (source.getShaderDefines().flags().contains("NO_OVERLAY")) b.withShaderDefine("NO_OVERLAY");
        if (input == DefaultVertexFormat.BLOCK) b.withShaderDefine("BLOCK_INPUT");
        if (data) b.withShaderDefine("ACTOR_DATA");
        return b.build();
    }

    public void record(RenderPass pass, Runnable drawFeatures) {
        replay.clear();
        recording = pass;
        try {
            drawFeatures.run();
        } finally {
            recording = null;
        }
    }

    private static PreparedRenderType withPipeline(PreparedRenderType type, RenderPipeline pipeline) {
        return new PreparedRenderType(type.name(), pipeline, type.oitPipelineSet(), type.dynamicTransforms(),
                type.scissorState(), type.textures());
    }

    public PreparedRenderType capture(PreparedRenderType type, ExecuteInfo info, RenderPass pass) {
        if (recording != pass || !eligible(type.pipeline()) || type.scissorState().enabled()) return type;
        var pair = pipelines.computeIfAbsent(type.pipeline(), p -> new Variant(variant(p, false), variant(p, true)));
        sun.queue(type, info);
        replay.add(new Replay(withPipeline(type, pair.data()), info));
        return withPipeline(type, pair.color());
    }

    /** Run after the original solid pass closes and before copying the opaque color/depth. */
    public void writeData(GpuTextureView solidData, GpuTextureView depth) {
        if (replay.isEmpty()) return;
        var descriptor = RenderPassDescriptor.builder(() -> "Voxel actor material")
                .withColorAttachment(solidData).withDepthAttachment(depth).build();
        try (var pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(descriptor)) {
            for (var d : replay) d.type().drawFromBuffer(d.info(), pass);
        } finally {
            replay.clear();
        }
    }

    public void reset() {
        recording = null;
        replay.clear();
        pipelines.clear();
        sun.close();
    }
}
