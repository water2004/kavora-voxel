package dev.kavora.shaders.terrain;

import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;

/** Known vertex and sampler contracts. Everything else retains its own GPU program. */
final class DrawInputs {
    private DrawInputs() {}

    private static boolean common(RenderPipeline p) {
        return p == RenderPipelines.ENTITY_SOLID || p == RenderPipelines.ENTITY_CUTOUT
                || p == RenderPipelines.ENTITY_CUTOUT_CULL || p == RenderPipelines.ITEM_CUTOUT;
    }

    static boolean surface(RenderPipeline p) {
        return common(p) || p == RenderPipelines.ENTITY_SOLID_Z_OFFSET_FORWARD
                || p == RenderPipelines.ENTITY_CUTOUT_Z_OFFSET || p == RenderPipelines.ARMOR_CUTOUT_NO_CULL
                || p == RenderPipelines.SOLID_BLOCK || p == RenderPipelines.CUTOUT_BLOCK
                || p == RenderPipelines.BANNER_PATTERN;
    }

    static boolean hand(RenderPipeline p) {
        return common(p) || p == RenderPipelines.ITEM_TRANSLUCENT || p == RenderPipelines.ENTITY_TRANSLUCENT;
    }

    static GpuTextureView base(PreparedRenderType draw) {
        if (draw.scissorState().enabled()) return null;
        GpuTextureView base = null;
        for (var binding : draw.textures()) {
            switch (binding.name()) {
                case "Sampler0" -> base = binding.textureView();
                case "Sampler1", "Sampler2" -> { /* overlay and lightmap */ }
                default -> { return null; }
            }
        }
        return base;
    }
}
