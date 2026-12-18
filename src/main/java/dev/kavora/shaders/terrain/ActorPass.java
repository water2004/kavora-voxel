package dev.kavora.shaders.terrain;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.UniformType;
import dev.kavora.shaders.terrain.ActorMaterials.Mode;
import dev.kavora.shaders.vk.SceneSpec.Stage;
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
    static final Identifier SOURCE = SceneShaders.id(dev.kavora.shaders.vk.SceneSpec.Stage.actor);
    private static final VertexFormat VELOCITY = VertexFormat.builder(0).addAttribute("ObjectDelta", GpuFormat.RGBA16_FLOAT).build();
    private record Variant(RenderPipeline color, RenderPipeline data, RenderPipeline movingData) {}
    private record Replay(PreparedRenderType type, ExecuteInfo info, GpuBufferSlice objects, GpuBufferSlice motion) {
        void draw(RenderPass pass) {
            if (objects!=null) pass.setVertexBuffer(1,objects);
            if (motion!=null) pass.setVertexBuffer(objects==null?1:2,motion);
            type.drawFromBuffer(info,pass);
        }
    }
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

    public boolean capturesActors() { return SceneShaders.enabled(dev.kavora.shaders.vk.SceneSpec.Stage.actor); }

    public void begin() {
        skins.clear();
        hands.begin();
        sun.begin();
    }

    public RenderType skin(Identifier texture) {
        skins.add(Minecraft.getInstance().getTextureManager().getTexture(texture).getTextureView());
        return RenderTypes.entityCutout(texture);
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
                .withCull(source.isCull())
                .withDepthStencilState(data ? new DepthStencilState(CompareOp.EQUAL, false) :
                        layer ? new DepthStencilState(CompareOp.GREATER_THAN, false) : source.getDepthStencilState());
        for (var group : source.getBindGroupLayouts()) b.withBindGroupLayout(group);
        String cutoff = source.getShaderDefines().values().get("ALPHA_CUTOUT");
        if (cutoff != null) b.withShaderDefine("ALPHA_CUTOUT", skin && !layer ? 1f : Float.parseFloat(cutoff));
        if (source.getShaderDefines().flags().contains("NO_OVERLAY")) b.withShaderDefine("NO_OVERLAY");
        if (input == DefaultVertexFormat.BLOCK) b.withShaderDefine("BLOCK_INPUT");
        if (data) {
            var targets=SceneShaders.targets;
            b.withShaderDefine("ACTOR_DATA");
            if (lab.mode()!=Mode.DISABLED) b.withShaderDefine("LAB_TARGET");
            targets.pipeline(b,targets.spec.targets(Stage.actor),0,target,lab.mode()!=Mode.DISABLED);
        } else {
            b.withColorTargetState(target);
            if (target.blendFunction().isPresent()) b.withShaderDefine("ACTOR_BLEND");
        }
        if (!lab.uniforms().isEmpty()) {
            var group=BindGroupLayout.builder();
            for (var sampler : lab.uniforms()) group.withUniform(sampler.name(),UniformType.COMBINED_IMAGE_SAMPLER);
            b.withBindGroupLayout(group.build()).withShaderDefine("LAB_PBR");
            if (lab.mode()!=Mode.ATLAS) b.withShaderDefine("LAB_SINGLE");
            if (lab.mode()==Mode.NORMAL || lab.mode()==Mode.BOTH) b.withShaderDefine("LAB_HAS_N");
            if (lab.mode()==Mode.SPECULAR || lab.mode()==Mode.BOTH) b.withShaderDefine("LAB_HAS_S");
        }
        var attributes=DynamicScene.attributes(Stage.actor);
        if (attributes!=null) b.withVertexBinding(1,attributes.format);
        if (moving) b.withShaderDefine("MOTION_READ").withVertexBinding(attributes==null?1:2, VELOCITY);
        return SceneShaders.build(b,Stage.actor);
    }

    public void record(RenderPass pass, Runnable drawFeatures) {
        replay.clear();
        recording = pass;
        SceneShaders.bind(pass,Stage.actor);
        try {
            drawFeatures.run();
            // Reversed depth rejects the already drawn opaque texels and any
            // hidden clothing. Blend only the visible outer layer into RGB.
            for (var layer : layers) layer.draw(pass);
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
        if (blended(p) || SceneShaders.targets.spec.targets(Stage.actor).length==0) return new Variant(color, null, null);
        return new Variant(color, variant(p,true,false,lab,skin),
                p.getVertexFormatBinding(0) == DefaultVertexFormat.ENTITY ? variant(p,true,true,lab,skin) : null);
    }

    public PreparedRenderType capture(PreparedRenderType type, ExecuteInfo info, RenderPass pass) {
        if (recording != pass) return hands.apply(type,info,pass);
        if (!DrawInputs.surface(type.pipeline())) return type;
        var texture = DrawInputs.base(type);
        if (texture == null) return type;
        if (SceneShaders.enabled(dev.kavora.shaders.vk.SceneSpec.Stage.shadow) && !blended(type.pipeline()))
            sun.queue(type,info);
        if (!capturesActors()) return type;
        var attributes=DynamicScene.attributes(Stage.actor);
        var objects=attributes==null?null:attributes.get(info,type.pipeline().getVertexFormatBinding(0));
        if (attributes!=null) {
            if (objects==null) return type;
            pass.setVertexBuffer(1,objects);
        }
        var lab = SceneCapture.INSTANCE.terrain.actorMaterial(texture);
        Variant pair;
        if (type.pipeline() == RenderPipelines.ENTITY_CUTOUT && skins.contains(texture)) {
            pair = skinPipelines.computeIfAbsent(lab.mode(), k -> variants(type.pipeline(),lab,true));
            var outer = layerPipelines.computeIfAbsent(lab.mode(), k ->
                    variant(RenderPipelines.ENTITY_TRANSLUCENT,false,false,lab,true));
            layers.add(new Replay(withPipeline(type,outer,lab),info,objects,null));
        } else {
            var cache = pipelines.computeIfAbsent(lab.mode(), k -> new IdentityHashMap<>());
            pair = cache.computeIfAbsent(type.pipeline(), p -> variants(p,lab,false));
        }
        // The opaque base owns the shared geometry's material, motion and shadow.
        if (pair.data() == null) return withPipeline(type,pair.color(),lab);
        GpuBufferSlice stream = pair.movingData() == null ? null : ActorMotion.INSTANCE.stream(info);
        replay.add(new Replay(withPipeline(type, stream == null ? pair.data() : pair.movingData(),lab), info, objects,stream));
        return withPipeline(type,pair.color(),lab);
    }

    /** Run after the original solid pass closes and before copying the opaque color/depth. */
    public void writeData(GpuTextureView depth) {
        var targets=SceneShaders.targets;
        if (targets.spec.targets(Stage.actor).length==0) {
            replay.clear();
            return;
        }
        var descriptor=RenderPassDescriptor.builder(() -> "Actor attributes").withDepthAttachment(depth);
        targets.attach(descriptor,targets.spec.targets(Stage.actor));
        try (var pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(descriptor.build())) {
            SceneShaders.bind(pass,Stage.actor);
            for (var d : replay) d.draw(pass);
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
