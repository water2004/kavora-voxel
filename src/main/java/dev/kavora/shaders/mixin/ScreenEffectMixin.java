package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.mojang.blaze3d.vertex.PoseStack;
import dev.kavora.shaders.shader.spi.HostSpec.Effect;
import net.minecraft.client.renderer.ScreenEffectRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import static dev.kavora.shaders.KavoraShaders.SHADERS;

@Mixin(ScreenEffectRenderer.class)
abstract class ScreenEffectMixin {
    @WrapWithCondition(method = "submit", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/ScreenEffectRenderer;submitWater(Lnet/minecraft/client/renderer/state/level/PlayerRenderState$WaterOverlay;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V"))
    private boolean voxel$water(PlayerRenderState.WaterOverlay water, PoseStack pose, SubmitNodeCollector nodes) {
        return !SHADERS.owns(Effect.WATER_OVERLAY);
    }
}
