package dev.kavora.shaders.terrain;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.joml.Vector4f;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.StagedVertexBuffer.ExecuteInfo;
import dev.kavora.shaders.vk.SceneSpec.Stage;
import net.minecraft.resources.Identifier;

import java.nio.ByteBuffer;
import java.util.IdentityHashMap;
import java.util.ArrayList;
import java.util.Optional;
import java.util.OptionalDouble;

/** The pack may take ownership of composition by owning layer.hand.
 * Keep complete colour coverage, including unknown game pipelines. Replay
 * depth-writing surfaces against the final depth for optional pack MRTs. */
public final class HandPass {
    private static final Identifier SHADER = SceneShaders.id(dev.kavora.shaders.vk.SceneSpec.Stage.hand);
    private final IdentityHashMap<RenderPipeline, RenderPipeline> variants = new IdentityHashMap<>();
    private final IdentityHashMap<RenderPipeline, RenderPipeline> data = new IdentityHashMap<>();
    private record Replay(PreparedRenderType type,ExecuteInfo info,GpuBufferSlice objects) {}
    private final ArrayList<Replay> replay=new ArrayList<>();
    private TextureTarget target;
    private ProjectionMatrixBuffer projection;
    private boolean captured,composed;
    private GpuBufferSlice uniforms;
    private boolean enabled;
    private RenderPass rendering;

    public void begin() { uniforms = null; enabled=captured=composed=false; }

    TextureTarget layer() { return captured?target:null; }

    void capture(Projection view,FeatureRenderDispatcher.PreparedFrame frame,int width,int height) {
        if (target==null) {
            target=new TextureTarget("First person",width,height,GpuFormat.RGBA8_UNORM,GpuFormat.D32_FLOAT);
            projection=new ProjectionMatrixBuffer("First person");
        } else if (width!=target.width || height!=target.height) target.resize(width,height);
        var targets=SceneShaders.targets;
        targets.resize(target,true);
        var encoder=RenderSystem.getDevice().createCommandEncoder();
        var old=RenderSystem.getProjectionMatrixBuffer();
        var type=RenderSystem.getProjectionType();
        RenderSystem.setProjectionMatrix(projection.getBuffer(view),ProjectionType.PERSPECTIVE);
        try {
            var depth=target.getDepthTextureView();
            try (var pass=encoder.createRenderPass(()->"First person",target.getColorTextureView(),
                    Optional.of(new Vector4f(0f)),depth,OptionalDouble.of(0))) {
                RenderSystem.bindDefaultUniforms(pass);
                if (frame!=null) draw(pass,()->FeatureRenderDispatcher.renderAllFeatures(pass,frame));
            }
            if (targets.spec.targets(Stage.hand).length!=0) {
                var descriptor=RenderPassDescriptor.builder(()->"First person attributes").withDepthAttachment(depth);
                targets.attach(descriptor,targets.spec.targets(Stage.hand));
                try (var pass=encoder.createRenderPass(descriptor.build())) {
                    SceneShaders.bind(pass,Stage.hand);
                    if (uniforms!=null) pass.setUniform("HeldLights",uniforms);
                    for (var d:replay) {
                        if (d.objects!=null) pass.setVertexBuffer(1,d.objects);
                        d.type.drawFromBuffer(d.info,pass);
                    }
                }
            }
            captured=true;
        } finally {
            replay.clear();
            RenderSystem.setProjectionMatrix(old,type);
        }
    }

    public void composed() { composed=captured; }

    /** Maintain depth for later vanilla screen effects and post chains.
     * Never suppress the normal draw when the graph skipped this frame. */
    public boolean restoreDepth(GpuTextureView depth) {
        if (!composed) return false;
        RenderSystem.getDevice().createCommandEncoder().copyTextureToTexture(
                target.getDepthTexture(),depth.texture(),0,0,0,0,0,target.width,target.height);
        return true;
    }

    public void prepare(ByteBuffer lights) {
        enabled=SceneShaders.enabled(dev.kavora.shaders.vk.SceneSpec.Stage.hand);
        if (!enabled || lights==null) return;
        var device = RenderSystem.getDevice();
        uniforms = device.createCommandEncoder().transientMemory().uploadStaging(lights,
                device.getDeviceInfo().limits().minUniformOffsetAlignment(), GpuBuffer.USAGE_UNIFORM);
    }

    public void draw(RenderPass pass, Runnable features) {
        if (enabled) {
            rendering = pass;
            SceneShaders.bind(pass,Stage.hand);
        }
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
        if (!captured && SceneShaders.targets.spec.targets(Stage.hand).length!=0 && p.getDepthStencilState()!=null && p.getDepthStencilState().writeDepth())
            replay.add(new Replay(replace(type,data.computeIfAbsent(p,k->variant(k,true))),info,objects));
        return replace(type,variants.computeIfAbsent(p,k->variant(k,false)));
    }

    private static PreparedRenderType replace(PreparedRenderType type,RenderPipeline pipeline) {
        return new PreparedRenderType(type.name(),pipeline,null,
                type.dynamicTransforms(), type.scissorState(), type.textures());
    }

    private RenderPipeline variant(RenderPipeline source,boolean data) {
        var builder = RenderPipeline.builder().withLocation(SHADER.withSuffix((data?"/data/":"/") + source.getLocation().getPath()))
                .withVertexShader(SHADER).withFragmentShader(SHADER)
                .withVertexBinding(0, source.getVertexFormatBinding(0)).withPrimitiveTopology(source.getPrimitiveTopology())
                .withCull(source.isCull());
        if (data) {
            var targets=SceneShaders.targets;
            builder.withShaderDefine("HAND_DATA").withDepthStencilState(new DepthStencilState(CompareOp.EQUAL,false));
            targets.pipeline(builder,targets.spec.targets(Stage.hand),0,ColorTargetState.DEFAULT,false);
        } else {
            builder.withColorTargetState(source.getColorTargetStates().getFirst())
                    .withDepthStencilState(source.getDepthStencilState());
            if (ActorPass.blended(source)) builder.withShaderDefine("HAND_BLEND");
        }
        for (var group : source.getBindGroupLayouts()) builder.withBindGroupLayout(group);
        var attributes=DynamicScene.attributes(Stage.hand);
        if (attributes!=null) builder.withVertexBinding(1,attributes.format);
        if (uniforms!=null) builder.withBindGroupLayout(BindGroupLayout.builder().withUniform("HeldLights", UniformType.UNIFORM_BUFFER).build());
        String cutoff = source.getShaderDefines().values().get("ALPHA_CUTOUT");
        if (cutoff != null) builder.withShaderDefine("ALPHA_CUTOUT", Float.parseFloat(cutoff));
        if (source.getShaderDefines().flags().contains("NO_OVERLAY")) builder.withShaderDefine("NO_OVERLAY");
        return SceneShaders.build(builder,Stage.hand);
    }

    void reset() {
        begin();
        rendering = null;
        variants.clear();
        data.clear();
        replay.clear();
        if (target!=null) target.destroyBuffers();
        if (projection!=null) projection.close();
        target=null;
        projection=null;
    }
}
