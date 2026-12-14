package dev.voxel.terrain;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.resources.Identifier;
import org.joml.Vector4f;

import java.util.IdentityHashMap;
import java.util.Optional;

/** Draw each Sodium group once, separating terrain and features so only terrain uses MRT. */
public final class Terrain implements AutoCloseable {
    private static final IdentityHashMap<RenderPipeline, RenderPipeline> VARIANTS = new IdentityHashMap<>();
    private static final Identifier SHADER = Identifier.fromNamespaceAndPath("voxelrenderer", "terrain");
    private static final IdentityHashMap<RenderPipeline, RenderPipeline> LAB = new IdentityHashMap<>();
    private static boolean drawing, withLab;
    private final LabAtlas materials = new LabAtlas();
    private final ActorMaterials actors = new ActorMaterials();
    private TextureTarget solidLab, translucentLab;
    private TextureTarget opaque, transparent;
    private boolean captured, hasVelocity;

    public static RenderPipeline pipeline(RenderPipeline original) {
        return drawing ? (withLab ? LAB : VARIANTS).computeIfAbsent(original, Terrain::variant) : original;
    }

    private static RenderPipeline variant(RenderPipeline original) {
        boolean blended = original.getColorTargetStates().getFirst().blendFunction().isPresent();
        boolean cutout = original.getShaderDefines().values().containsKey("ALPHA_CUTOUT");
        String name = blended ? "translucent" : cutout ? "cutout" : "opaque";
        // Preserve opacity in the first attachment. The second writes alpha 1 so
        // that its geometric normal and material always describe the nearest pane.
        // OVERLAY in 26.3 adds the destination RGB. Source-over colour
        // with replacement alpha also lets the second attachment write
        // an exact identifier because its source alpha is always one.
        var output = blended ? new ColorTargetState(new BlendFunction(
                BlendFactor.SRC_ALPHA, BlendFactor.ONE_MINUS_SRC_ALPHA,
                BlendFactor.ONE, BlendFactor.ZERO)) : ColorTargetState.DEFAULT;
        var builder = RenderPipeline.builder().withLocation(SHADER.withSuffix((withLab ? "/lab/" : "/") + name))
                .withVertexShader(SHADER).withFragmentShader(SHADER)
                .withShaderDefine("USE_VERTEX_COMPRESSION")
                .withVertexBinding(0, original.getVertexFormatBinding(0))
                .withPrimitiveTopology(original.getPrimitiveTopology()).withCull(original.isCull())
                .withPushConstantSize(original.pushConstantSize())
                .withDepthStencilState(original.getDepthStencilState())
                .withColorTargetState(0, output).withColorTargetState(1, output);
        for (var layout : original.getBindGroupLayouts()) builder.withBindGroupLayout(layout);
        if (withLab) builder.withColorTargetState(2,
                new ColorTargetState(output.blendFunction(),GpuFormat.RGBA16_UNORM,output.writeMask()))
                .withShaderDefine("LAB_PBR")
                .withBindGroupLayout(BindGroupLayout.builder().withUniform("u_LabIndex", UniformType.COMBINED_IMAGE_SAMPLER).build());
        if (blended) builder.withShaderDefine("TRANSPARENT");
        else if (cutout) builder.withShaderDefine("CUTOUT");
        return builder.build();
    }

    public boolean captured() { return captured; }
    public GpuTextureView solidData() { return captured ? opaque.getColorTextureView() : null; }
    public GpuTextureView translucentData() { return captured ? transparent.getColorTextureView() : null; }

    public GpuTextureView labIndex() { return captured ? materials.index : null; }
    public GpuTextureView solidLab() { return labIndex()!=null ? solidLab.getColorTextureView() : null; }
    public GpuTextureView translucentLab() { return labIndex()!=null ? translucentLab.getColorTextureView() : null; }

    public void reset() { captured = hasVelocity = false; }

    public void recordActors(GpuTextureView depth) {
        // The actor pass writes motion into the not-yet-used translucency
        // attachment. A glass or water fragment replaces it at its own pixel.
        hasVelocity = ActorPass.INSTANCE.writeData(solidData(), depth, translucentData(),solidLab());
    }

    public void draw(RenderTarget target, ChunkSectionsToRender chunks, GpuSampler sampler, GpuTextureView atlas,
                     ChunkSectionLayerGroup group) {
        if (!chunks.getClass().getName().equals("net.caffeinemc.mods.sodium.client.util.SodiumChunkSection")) return;
        if (opaque == null) {
            opaque = new TextureTarget("Solid material", target.width, target.height, GpuFormat.RGBA8_UNORM, null);
            transparent = new TextureTarget("Translucent material", target.width, target.height, GpuFormat.RGBA8_UNORM, null);
        } else if (opaque.width != target.width || opaque.height != target.height) {
            opaque.resize(target.width, target.height);
            transparent.resize(target.width, target.height);
        }
        boolean solid = group == ChunkSectionLayerGroup.OPAQUE;
        if (LabMipmaps.ENABLED && (solid || !captured)) {
            var blocks = net.minecraft.client.Minecraft.getInstance().getAtlasManager()
                    .getAtlasOrThrow(net.minecraft.data.AtlasIds.BLOCKS);
            if (blocks.getTextureView()!=materials.atlas) actors.close();
            materials.prepare(blocks);
            actors.prepare(materials);
        }
        if (materials.index==null) releaseLab();
        else if (solidLab==null) {
            solidLab = new TextureTarget("Opaque LabPBR",target.width,target.height,GpuFormat.RGBA16_UNORM,null);
            translucentLab = new TextureTarget("Translucent LabPBR",target.width,target.height,GpuFormat.RGBA16_UNORM,null);
        } else if (solidLab.width!=target.width || solidLab.height!=target.height) {
            solidLab.resize(target.width,target.height);
            translucentLab.resize(target.width,target.height);
        }
        var data = solid ? opaque : transparent;
        var descriptor = RenderPassDescriptor.builder(() -> "Voxel " + group)
                .withColorAttachment(target.getColorTextureView())
                .withColorAttachment(data.getColorTextureView(), hasVelocity ? Optional.empty() : Optional.of(new Vector4f()))
                .withDepthAttachment(target.getDepthTextureView());
        if (materials.index!=null) descriptor.withColorAttachment((solid ? solidLab : translucentLab).getColorTextureView(),
                Optional.of(new Vector4f()));
        try (var pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(descriptor.build())) {
            withLab = materials.index!=null;
            if (withLab) pass.setUniform("u_LabIndex",materials.index,
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            drawing = true;
            chunks.renderGroup(group, pass, sampler, atlas, false);
            captured = true;
        } finally {
            drawing = false;
        }
    }

    ActorMaterials.Inputs actorMaterial(net.minecraft.client.renderer.rendertype.PreparedRenderType type) {
        return actors.select(type,materials);
    }

    private void releaseLab() {
        if (solidLab!=null) solidLab.destroyBuffers();
        if (translucentLab!=null) translucentLab.destroyBuffers();
        solidLab = translucentLab = null;
    }

    @Override
    public void close() {
        actors.close();
        materials.close();
        releaseLab();
        LAB.clear();
        if (opaque != null) opaque.destroyBuffers();
        if (transparent != null) transparent.destroyBuffers();
        opaque = transparent = null;
        captured = false;
        VARIANTS.clear();
    }
}
