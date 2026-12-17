package dev.voxel.terrain;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import org.joml.Vector4f;
import java.util.Optional;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.UniformType;
import dev.voxel.terrain.ActorMaterials.Mode;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.EnumMap;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.StagedVertexBuffer.ExecuteInfo;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.resources.Identifier;

/** Render thread only. Scope to the level's solid feature pass after terrain capture. */
public final class ActorPass {
    public static final ActorPass INSTANCE = new ActorPass();
    static final Identifier SOURCE = Identifier.fromNamespaceAndPath("kavora-voxel", "actor");
    private static final VertexFormat VELOCITY = VertexFormat.builder(0).addAttribute("ObjectDelta", GpuFormat.RGBA16_FLOAT).build();
    private record Variant(RenderPipeline color, RenderPipeline data, RenderPipeline movingData) {}
    private record Replay(PreparedRenderType type, ExecuteInfo info, GpuBufferSlice stream) {}
    private final EnumMap<Mode,IdentityHashMap<RenderPipeline,Variant>> pipelines = new EnumMap<>(Mode.class);
    private final EnumMap<Mode,Variant> skinPipelines = new EnumMap<>(Mode.class);
    private final EnumMap<Mode,RenderPipeline> layerPipelines = new EnumMap<>(Mode.class);
    private final Set<GpuTextureView> skins = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    private final ArrayList<Replay> layers = new ArrayList<>();
    private final ArrayList<Replay> replay = new ArrayList<>();
    public final HandPass hands = new HandPass();
    public final ActorSun sun = new ActorSun();
    private RenderPass recording;

    private ActorPass() {}

    public void begin() {
        skins.clear();
        hands.begin();
        sun.begin();
    }

    public RenderType skin(Identifier texture) {
        skins.add(Minecraft.getInstance().getTextureManager().getTexture(texture).getTextureView());
        return RenderTypes.entityCutout(texture);
    }

    private boolean isSkin(PreparedRenderType type) {
        if (type.pipeline() != RenderPipelines.ENTITY_CUTOUT || skins.isEmpty()) return false;
        for (var texture : type.textures())
            if (texture.name().equals("Sampler0")) return skins.contains(texture.textureView());
        return false;
    }

    public static boolean eligible(RenderPipeline source) {
        return source == RenderPipelines.ENTITY_SOLID || source == RenderPipelines.ENTITY_SOLID_Z_OFFSET_FORWARD
                || source == RenderPipelines.ENTITY_CUTOUT || source == RenderPipelines.ENTITY_CUTOUT_CULL
                || source == RenderPipelines.ENTITY_CUTOUT_Z_OFFSET || source == RenderPipelines.ARMOR_CUTOUT_NO_CULL
                || source == RenderPipelines.ITEM_CUTOUT || source == RenderPipelines.SOLID_BLOCK
                || source == RenderPipelines.CUTOUT_BLOCK || source == RenderPipelines.BANNER_PATTERN;
    }

    static boolean blended(RenderPipeline source) {
        return source.getColorTargetStates().getFirst().blendFunction().isPresent();
    }

    private static RenderPipeline variant(RenderPipeline source, boolean data, boolean moving, ActorMaterials.Inputs lab, boolean skin) {
        var input = source.getVertexFormatBinding(0);
        var name = SOURCE.withSuffix("/" + lab.mode().name().toLowerCase(java.util.Locale.ROOT) + "/" + source.getLocation().getPath() + (moving ? "_moving" : data ? "_data" : "_color"));
        if (skin) name = name.withSuffix("_skin");
        boolean layer = skin && blended(source);
        var target = data ? ColorTargetState.DEFAULT : source.getColorTargetStates().getFirst();
        if (target.blendFunction().isPresent()) {
            // Use source alpha for coverage, but keep the base actor's tag in destination alpha.
            target = new ColorTargetState(target.blendFunction(), target.format(),
                    target.writeMask() & ColorTargetState.WRITE_COLOR);
        }
        var b = RenderPipeline.builder().withLocation(name).withVertexShader(SOURCE).withFragmentShader(SOURCE)
                .withVertexBinding(0, input).withPrimitiveTopology(source.getPrimitiveTopology())
                .withCull(source.isCull()).withColorTargetState(target)
                .withDepthStencilState(data ? new DepthStencilState(CompareOp.EQUAL, false) :
                        layer ? new DepthStencilState(CompareOp.GREATER_THAN, false) : source.getDepthStencilState());
        for (var group : source.getBindGroupLayouts()) b.withBindGroupLayout(group);
        String cutoff = source.getShaderDefines().values().get("ALPHA_CUTOUT");
        if (cutoff != null) b.withShaderDefine("ALPHA_CUTOUT", skin && !layer ? 1f : Float.parseFloat(cutoff));
        if (source.getShaderDefines().flags().contains("NO_OVERLAY")) b.withShaderDefine("NO_OVERLAY");
        if (input == DefaultVertexFormat.BLOCK) b.withShaderDefine("BLOCK_INPUT");
        if (data) b.withShaderDefine("ACTOR_DATA").withColorTargetState(1, ColorTargetState.DEFAULT);
        else if (target.blendFunction().isPresent()) b.withShaderDefine("ACTOR_BLEND");
        if (data && lab.mode()!=Mode.DISABLED) b.withShaderDefine("LAB_TARGET").withColorTargetState(2,
                new ColorTargetState(Optional.empty(),GpuFormat.RGBA16_UNORM,ColorTargetState.WRITE_ALL));
        if (!lab.uniforms().isEmpty()) {
            var group=BindGroupLayout.builder();
            for (var sampler : lab.uniforms()) group.withUniform(sampler.name(),UniformType.COMBINED_IMAGE_SAMPLER);
            b.withBindGroupLayout(group.build()).withShaderDefine("LAB_PBR");
            if (lab.mode()!=Mode.ATLAS) b.withShaderDefine("LAB_SINGLE");
            if (lab.mode()==Mode.NORMAL || lab.mode()==Mode.BOTH) b.withShaderDefine("LAB_HAS_N");
            if (lab.mode()==Mode.SPECULAR || lab.mode()==Mode.BOTH) b.withShaderDefine("LAB_HAS_S");
        }
        if (moving) b.withShaderDefine("MOTION_READ").withVertexBinding(1, VELOCITY);
        return b.build();
    }

    public void record(RenderPass pass, Runnable drawFeatures) {
        replay.clear();
        recording = pass;
        try {
            drawFeatures.run();
            // Reversed depth rejects the already drawn opaque texels and any
            // hidden clothing. Blend only the visible outer layer into RGB.
            for (var layer : layers) layer.type().drawFromBuffer(layer.info(), pass);
        } finally {
            layers.clear();
            skins.clear();
            recording = null;
        }
    }

    private static PreparedRenderType withPipeline(PreparedRenderType type, RenderPipeline pipeline, ActorMaterials.Inputs lab) {
        var textures=type.textures();
        if (!lab.uniforms().isEmpty()) {
            textures=new ArrayList<>(textures);
            textures.addAll(lab.uniforms());
        }
        return new PreparedRenderType(type.name(), pipeline, type.oitPipelineSet(), type.dynamicTransforms(),
                type.scissorState(), textures);
    }

    private static Variant variants(RenderPipeline p, ActorMaterials.Inputs lab, boolean skin) {
        var color = variant(p,false,false,lab,skin);
        if (blended(p)) return new Variant(color, null, null);
        return new Variant(color, variant(p,true,false,lab,skin),
                p.getVertexFormatBinding(0) == DefaultVertexFormat.ENTITY ? variant(p,true,true,lab,skin) : null);
    }

    public PreparedRenderType capture(PreparedRenderType type, ExecuteInfo info, RenderPass pass) {
        if (recording != pass) return hands.apply(type, pass);
        if (!eligible(type.pipeline()) || type.scissorState().enabled()) return type;
        var lab=dev.voxel.HybridRenderer.INSTANCE.terrain.actorMaterial(type);
        Variant pair;
        if (isSkin(type)) {
            pair = skinPipelines.computeIfAbsent(lab.mode(), k -> variants(type.pipeline(),lab,true));
            var outer = layerPipelines.computeIfAbsent(lab.mode(), k ->
                    variant(RenderPipelines.ENTITY_TRANSLUCENT,false,false,lab,true));
            layers.add(new Replay(withPipeline(type,outer,lab),info,null));
        } else {
            var cache = pipelines.computeIfAbsent(lab.mode(), k -> new IdentityHashMap<>());
            pair = cache.computeIfAbsent(type.pipeline(), p -> variants(p,lab,false));
        }
        // The opaque base owns the shared geometry's material, motion and shadow.
        if (pair.data() == null) return withPipeline(type,pair.color(),lab);
        GpuBufferSlice stream = pair.movingData() == null ? null : ActorMotion.INSTANCE.stream(info);
        sun.queue(type, info);
        replay.add(new Replay(withPipeline(type, stream == null ? pair.data() : pair.movingData(),lab), info, stream));
        return withPipeline(type,pair.color(),lab);
    }

    /** Run after the original solid pass closes and before copying the opaque color/depth. */
    public boolean writeData(GpuTextureView solidData, GpuTextureView depth, GpuTextureView translucentData, GpuTextureView lab) {
        if (replay.isEmpty()) return false;
        var descriptor = RenderPassDescriptor.builder(() -> "Voxel actor material")
                .withColorAttachment(solidData).withColorAttachment(translucentData, Optional.of(new Vector4f()))
                .withDepthAttachment(depth);
        if (lab!=null) descriptor.withColorAttachment(lab);
        try (var pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(descriptor.build())) {
            for (var d : replay) {
                if (d.stream() != null) pass.setVertexBuffer(1, d.stream());
                d.type().drawFromBuffer(d.info(), pass);
            }
            return true;
        } finally {
            replay.clear();
        }
    }

    public void reset() {
        recording = null;
        replay.clear();
        pipelines.clear();
        skinPipelines.clear();
        layerPipelines.clear();
        skins.clear();
        layers.clear();
        hands.reset();
        sun.close();
    }
}
