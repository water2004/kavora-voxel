package dev.voxel.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import static dev.voxel.KavoraVoxel.SHADERS;
import net.minecraft.client.gui.render.GuiRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import java.util.function.Supplier;

/** Repeat only the prepared GPU draw list, never GUI extraction or item preparation.
 * In particular, vignette and crosshair blending must see their own scene colour. */
@Mixin(GuiRenderer.class)
abstract class HudFrameMixin {
    @WrapOperation(method = "draw", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/gui/render/GuiRenderer;executeDrawRange(Ljava/util/function/Supplier;Lcom/mojang/blaze3d/pipeline/RenderTarget;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;II)V"))
    private void voxel$drawHud(GuiRenderer gui, Supplier<String> label, RenderTarget target,
                               GpuBufferSlice transforms, int from, int to, Operation<Void> draw) {
        var extra = SHADERS.overlayTarget(target.getColorTextureView());
        if (extra != null) {
            RenderSystem.getDevice().createCommandEncoder().clearDepthTexture(extra.getDepthTexture(),0.0);
            draw.call(gui,label,extra,transforms,from,to);
        }
        draw.call(gui,label,target,transforms,from,to);
    }
}
