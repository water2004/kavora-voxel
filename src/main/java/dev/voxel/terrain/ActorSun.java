package dev.voxel.terrain;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.voxel.Daylight;
import dev.voxel.vk.SceneSpec;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.OptionalDouble;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.StagedVertexBuffer.ExecuteInfo;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/** Optional sun/moon depth map for solid feature geometry submitted by Minecraft this frame. */
public final class ActorSun implements AutoCloseable {
    private static final Identifier SHADER = SceneShaders.id(dev.voxel.vk.SceneSpec.Stage.shadow);
    private record Draw(PreparedRenderType type, ExecuteInfo info) {}
    private final ArrayList<Draw> draws = new ArrayList<>();
    private final IdentityHashMap<RenderPipeline,RenderPipeline> pipelines = new IdentityHashMap<>();
    private TextureTarget target;
    private final Matrix4f projection = new Matrix4f();
    private boolean ready;

    public void begin() { draws.clear(); ready = false; }
    public void queue(PreparedRenderType original, ExecuteInfo info) { draws.add(new Draw(original,info)); }
    public org.joml.Matrix4fc projection() { return ready ? projection : null; }
    public GpuTextureView depth() { return ready ? target.getDepthTextureView() : null; }

    static RenderPipeline variant(RenderPipeline source) {
        var format = source.getVertexFormatBinding(0);
        var b = RenderPipeline.builder().withLocation(SHADER.withSuffix("/" + source.getLocation().getPath()))
                .withVertexShader(SHADER).withFragmentShader(SHADER)
                .withVertexBinding(0,format).withPrimitiveTopology(source.getPrimitiveTopology())
                .withCull(false).withDepthStencilState(DepthStencilState.DEFAULT)
                .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS);
        String cutoff = source.getShaderDefines().values().get("ALPHA_CUTOUT");
        if (cutoff != null) b.withShaderDefine("ALPHA_CUTOUT",Float.parseFloat(cutoff))
                .withBindGroupLayout(BindGroupLayouts.SAMPLER0);
        if (format == DefaultVertexFormat.BLOCK) b.withShaderDefine("BLOCK_INPUT");
        return SceneShaders.build(b,SceneSpec.Stage.shadow);
    }

    private static float snap(double position,SceneSpec.Shadow options) {
        double pixel=position*options.resolution()/options.width();
        return (float)((pixel-Math.floor(pixel))*2/options.resolution());
    }

    // Geometry positions are relative to the camera. Snap in world space and
    // publish the very same matrix used for rasterization to the receiver.
    public void render(Vec3 eye, float sunAngle) {
        if (draws.isEmpty()) return;
        var shadow=SceneShaders.targets.spec.shadow;
        int side=shadow.resolution();
        if (target==null) target=new TextureTarget("Actor sunlight",side,side,null,GpuFormat.D32_FLOAT);
        var light=Daylight.at(sunAngle);
        float x=light.lightX(), y=light.lightY(), scale=2/shadow.width();
        projection.zero()
                .m00(y*scale).m10(-x*scale).m30(snap(eye.x*y-eye.y*x,shadow))
                .m21(scale).m31(snap(eye.z,shadow))
                .m02(x/shadow.depth()).m12(y/shadow.depth()).m32(.5f).m33(1f);
        var transform = RenderSystem.getDynamicUniforms().writeTransform(projection);
        var descriptor = RenderPassDescriptor.builder(() -> "Actor sunlight")
                .withDepthAttachment(target.getDepthTextureView(),OptionalDouble.of(0)).build();
        try (var pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(descriptor)) {
            SceneShaders.bind(pass,SceneSpec.Stage.shadow);
            for (var d : draws) {
                var type = d.type();
                var pipeline = pipelines.computeIfAbsent(type.pipeline(),ActorSun::variant);
                var caster = new PreparedRenderType(type.name(),pipeline,null,transform,type.scissorState(),type.textures());
                caster.drawFromBuffer(d.info(),pass);
            }
            ready = true;
        } finally {
            draws.clear();
        }
    }

    @Override public void close() {
        begin();
        pipelines.clear();
        if (target != null) target.destroyBuffers();
        target = null;
    }
}
