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
    private static final Identifier SHADER = Identifier.fromNamespaceAndPath("voxelrenderer","actor_sun");
    private record Draw(PreparedRenderType type, ExecuteInfo info) {}
    private final ArrayList<Draw> draws = new ArrayList<>();
    private final IdentityHashMap<RenderPipeline,RenderPipeline> pipelines = new IdentityHashMap<>();
    private TextureTarget target;
    private int phase;

    public void begin() { draws.clear(); phase = 0; }
    public void queue(PreparedRenderType original, ExecuteInfo info) { draws.add(new Draw(original,info)); }
    public float phaseCode() { return phase; } // use timing.w, zero disables sampling
    public GpuTextureView depth() { return phase == 0 ? null : target.getDepthTextureView(); }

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
        return b.build();
    }

    private static int phase(double position) {
        double scaled = position * 16.;
        return (int)Math.floor((scaled-Math.floor(scaled))*1024.);
    }

    // Project horizontal-to-light at 16 texels/m, world Z at 16 texels/m, depth along L.
    // The two fractional texel phases fit exactly in a single 32-bit float.
    static int projection(Matrix4f matrix, Vec3 eye, float angle) {
        var light = Daylight.at(angle);
        float x = light.lightX(), y = light.lightY();
        int u = phase(eye.x*y - eye.y*x), v = phase(eye.z);
        matrix.zero()
                .m00(y/16f).m10(-x/16f).m30((u/1024f)/256f)
                .m21(1/16f).m31((v/1024f)/256f)
                .m02(x/128f).m12(y/128f).m32(.5f).m33(1f);
        return 1 + u + (v<<10);
    }

    public void render(Vec3 eye, float sunAngle) {
        if (draws.isEmpty()) return;
        if (target == null) target = new TextureTarget("Actor sunlight",512,512,null,GpuFormat.D32_FLOAT);
        var ortho = new Matrix4f();
        int phaseCode = projection(ortho,eye,sunAngle);
        var transform = RenderSystem.getDynamicUniforms().writeTransform(ortho);
        var descriptor = RenderPassDescriptor.builder(() -> "Actor sunlight")
                .withDepthAttachment(target.getDepthTextureView(),OptionalDouble.of(0)).build();
        try (var pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(descriptor)) {
            for (var d : draws) {
                var type = d.type();
                var pipeline = pipelines.computeIfAbsent(type.pipeline(),ActorSun::variant);
                var shadow = new PreparedRenderType(type.name(),pipeline,null,transform,type.scissorState(),type.textures());
                shadow.drawFromBuffer(d.info(),pass);
            }
            phase = phaseCode;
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
