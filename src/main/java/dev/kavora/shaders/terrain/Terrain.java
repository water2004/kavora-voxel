package dev.kavora.shaders.terrain;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import java.util.function.Consumer;

import java.util.IdentityHashMap;
import dev.kavora.shaders.vk.SceneSpec.Stage;

/** Draw each Sodium group once, separating terrain and features so only terrain uses MRT. */
public final class Terrain implements AutoCloseable {
    private static final IdentityHashMap<RenderPipeline, RenderPipeline> VARIANTS = new IdentityHashMap<>();
    private static final IdentityHashMap<RenderPipeline, RenderPipeline> LAB = new IdentityHashMap<>();
    private static boolean drawing, withLab;
    private final LabAtlas materials = new LabAtlas();
    final ActorMaterials actors = new ActorMaterials();
    private boolean captured;

    public static RenderPipeline pipeline(RenderPipeline original) {
        return drawing ? (withLab ? LAB : VARIANTS).computeIfAbsent(original, Terrain::variant) : original;
    }

    private static RenderPipeline variant(RenderPipeline original) {
        boolean blended = original.getColorTargetStates().getFirst().blendFunction().isPresent();
        boolean cutout = original.getShaderDefines().values().containsKey("ALPHA_CUTOUT");
        String name = blended ? "translucent" : cutout ? "cutout" : "opaque";
        // Source over, preserving the last fragment's alpha. Attachments with alpha=1 replace.
        var output = blended ? new ColorTargetState(new BlendFunction(
                BlendFactor.SRC_ALPHA, BlendFactor.ONE_MINUS_SRC_ALPHA,
                BlendFactor.ONE, BlendFactor.ZERO)) : ColorTargetState.DEFAULT;
        var shader = SceneShaders.id(blended ? Stage.translucent : Stage.opaque);
        var builder = RenderPipeline.builder().withLocation(shader.withSuffix((withLab ? "/lab/" : "/") + name))
                .withVertexShader(shader).withFragmentShader(shader)
                .withShaderDefine("USE_VERTEX_COMPRESSION")
                .withVertexBinding(0, original.getVertexFormatBinding(0))
                .withPrimitiveTopology(original.getPrimitiveTopology()).withCull(original.isCull())
                .withPushConstantSize(original.pushConstantSize())
                .withDepthStencilState(original.getDepthStencilState())
                .withColorTargetState(0, output);
        var targets=SceneShaders.targets;
        targets.pipeline(builder,blended ? targets.spec.targets(Stage.translucent) : targets.spec.targets(Stage.opaque),1,output,withLab);
        for (var layout : original.getBindGroupLayouts()) builder.withBindGroupLayout(layout);
        if (withLab) builder
                .withShaderDefine("LAB_PBR")
                .withBindGroupLayout(BindGroupLayout.builder().withUniform("u_LabIndex", UniformType.COMBINED_IMAGE_SAMPLER).build());
        if (blended) builder.withShaderDefine("TRANSPARENT");
        else if (cutout) builder.withShaderDefine("CUTOUT");
        return SceneShaders.build(builder,blended?Stage.translucent:Stage.opaque);
    }

    public boolean captured() { return captured; }
    public GpuTextureView labIndex() { return captured && SceneShaders.targets.lab ? materials.index : null; }
    public void reset() { captured=false; }

    public void recordActors(GpuTextureView depth) {
        ActorPass.INSTANCE.writeData(depth);
    }

    void prepareMaterials() {
        var blocks=net.minecraft.client.Minecraft.getInstance().getAtlasManager()
                .getAtlasOrThrow(net.minecraft.data.AtlasIds.BLOCKS);
        if (blocks.getTextureView()!=materials.atlas) actors.close();
        materials.prepare(blocks);
        actors.prepare(materials);
    }

    public void draw(RenderTarget target, ChunkSectionLayerGroup group, Consumer<RenderPass> render) {
        boolean solid = group == ChunkSectionLayerGroup.OPAQUE;
        var targets=SceneShaders.targets;
        if (targets.lab && LabMipmaps.ENABLED && (solid || !captured)) prepareMaterials();
        if (solid || !captured) targets.begin(target,targets.lab && materials.index!=null);
        var descriptor = RenderPassDescriptor.builder(() -> "Scene " + group)
                .withColorAttachment(target.getColorTextureView())
                .withDepthAttachment(target.getDepthTextureView());
        targets.attach(descriptor,solid ? targets.spec.targets(Stage.opaque) : targets.spec.targets(Stage.translucent));
        try (var pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(descriptor.build())) {
            drawing = SceneShaders.enabled(solid?Stage.opaque:Stage.translucent);
            withLab = drawing && targets.lab && materials.index!=null;
            if (drawing) SceneShaders.bind(pass,solid?Stage.opaque:Stage.translucent);
            if (withLab) pass.setUniform("u_LabIndex",materials.index,
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            render.accept(pass);
            captured = true;
        } finally {
            drawing = false;
        }
    }

    ActorMaterials.Inputs actorMaterial(GpuTextureView base) {
        return actors.select(base, materials);
    }

    @Override public void close() {
        actors.close();
        materials.close();
        LAB.clear();
        captured = false;
        VARIANTS.clear();
    }
}
