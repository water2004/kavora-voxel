package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.renderer.SkyRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import static dev.kavora.shaders.KavoraShaders.SHADERS;

/** SkyRenderer outlives any particular reconstruction target. Store its
 * owner and resolve both attachments when drawing, just like LevelRenderer. */
@Mixin(SkyRenderer.class)
abstract class SkyRendererMixin {
    @ModifyVariable(method = "<init>", at = @At("HEAD"), argsOnly = true)
    private static RenderTarget voxel$owner(RenderTarget target) {
        return SHADERS.persistentTarget(target);
    }

    @ModifyExpressionValue(method = "render", at = @At(value = "FIELD", target =
            "Lnet/minecraft/client/renderer/SkyRenderer;renderTarget:Lcom/mojang/blaze3d/pipeline/RenderTarget;"))
    private RenderTarget voxel$target(RenderTarget target) {
        return SHADERS.worldTarget(target);
    }
}
