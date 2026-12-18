package dev.kavora.shaders.frame;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.resources.Identifier;
import org.joml.Vector4f;

import java.util.Optional;

/** One full-resolution hand and screen-effects layer for all presentation times.
 * Minecraft keeps its projection, depth attachment and feature dispatcher. */
final class Foreground {
    private static final RenderPipeline OVER = RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("kavora-shaders", "foreground"))
            .withVertexShader("core/screenquad").withFragmentShader("core/blit_screen")
            .withBindGroupLayout(BindGroupLayouts.IN_SAMPLER)
            .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA))
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).build();

    private GpuTextureView layer;

    GpuTextureView begin(RenderTarget scratch) {
        if (layer == null) {
            layer = scratch.getColorTextureView();
            RenderSystem.getDevice().createCommandEncoder().clearColorTexture(scratch.getColorTexture(), new Vector4f(0f));
        }
        return layer;
    }

    void finish(RenderTarget real, java.util.List<? extends RenderTarget> generated) {
        if (layer == null) return;
        try {
            composite(real,layer);
            for (var target : generated) composite(target,layer);
        } finally {
            reset();
        }
    }

    void reset() { layer = null; }

    static void composite(RenderTarget target,GpuTextureView layer) {
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        try (var pass = encoder.createRenderPass(() -> "Composite foreground", target.getColorTextureView(), Optional.empty())) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(OVER));
            pass.setUniform("InSampler", layer, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            pass.draw(3, 1, 0, 0);
        }
    }
}
