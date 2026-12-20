package dev.voxel.terrain;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import org.lwjgl.system.MemoryStack;
import java.util.function.Consumer;

import java.util.IdentityHashMap;
import dev.voxel.vk.SceneSpec.Stage;

/** Draw each Sodium group once, separating terrain and features so only terrain uses MRT. */
public final class Terrain implements AutoCloseable {
    private static final IdentityHashMap<RenderPipeline, RenderPipeline> VARIANTS = new IdentityHashMap<>();
    private static final IdentityHashMap<RenderPipeline, RenderPipeline> LAB = new IdentityHashMap<>();
    private static boolean drawing, withLab;
    private final LabAtlas materials = new LabAtlas();
    final ActorMaterials actors = new ActorMaterials();
    private boolean captured;
    private float lightX, lightY, reliefDepth, normalStrength;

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
        if (withLab) {
            var lab=BindGroupLayout.builder().withUniform("u_LabIndex", UniformType.COMBINED_IMAGE_SAMPLER)
                    .withUniform("u_LabPlanes",UniformType.COMBINED_IMAGE_SAMPLER);
            lab.withUniform("TerrainMaterial",UniformType.UNIFORM_BUFFER);
            builder.withShaderDefine("LAB_PBR").withBindGroupLayout(lab.build());
        }
        if (blended) builder.withShaderDefine("TRANSPARENT");
        else if (cutout) builder.withShaderDefine("CUTOUT");
        return builder.build();
    }

    public boolean captured() { return captured; }
    public GpuTextureView labIndex() { return captured && SceneShaders.targets.lab ? materials.index : null; }
    GpuTextureView labPlanes() { return labIndex()==null ? null : materials.planes(); }
    public void begin(boolean keyLight,float angle,float reliefDepth,float normalStrength) {
        this.reliefDepth=reliefDepth;
        this.normalStrength=normalStrength;
        captured=false;
        lightX=keyLight ? (float)Math.sin(angle) : 0;
        lightY=keyLight ? (float)Math.cos(angle) : 0;
    }

    private GpuBufferSlice materialSettings(boolean solid) {
        var device=RenderSystem.getDevice();
        try (var stack=MemoryStack.stackPush()) {
            var data=stack.malloc(16).putFloat(solid?lightX:0).putFloat(solid?lightY:0)
                    .putFloat(reliefDepth).putFloat(normalStrength).flip();
            return device.createCommandEncoder().transientMemory().uploadStaging(data,
                    device.getDeviceInfo().limits().minUniformOffsetAlignment(),GpuBuffer.USAGE_UNIFORM);
        }
    }

    public void recordActors(GpuTextureView depth) {
        ActorPass.INSTANCE.writeData(depth);
    }

    public void releaseStaleMaterials() {
        if (materials.atlas==null || !materials.atlas.isClosed()) return;
        actors.close();
        materials.close();
        if (SceneShaders.targets!=null) SceneShaders.targets.releaseMaterials();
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
        boolean enabled=SceneShaders.enabled(solid?Stage.opaque:Stage.translucent);
        boolean lab=enabled && targets.lab && materials.index!=null;
        var material=lab ? materialSettings(solid) : null;
        try (var pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(descriptor.build())) {
            drawing = enabled;
            withLab = lab;
            if (withLab) {
                var cache=RenderSystem.getSamplerCache();
                var filter=net.caffeinemc.mods.sodium.client.SodiumClientMod.options().quality.pixelFilteringMode;
                pass.setUniform("u_LabIndex",materials.index,cache.getClampToEdge(FilterMode.NEAREST));
                pass.setUniform("u_LabPlanes",materials.planes(),cache.getClampToEdge(filter,true));
            }
            if (material!=null) pass.setUniform("TerrainMaterial",material);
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
