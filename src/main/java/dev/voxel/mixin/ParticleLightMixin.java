package dev.voxel.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.voxel.terrain.SceneCapture;
import net.minecraft.client.renderer.feature.QuadParticleFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(QuadParticleFeatureRenderer.class)
abstract class ParticleLightMixin {
    @ModifyExpressionValue(method = "executeGroup", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/feature/FeatureFrameContext;lightmap()Lcom/mojang/renderpearl/api/textures/GpuTextureView;"))
    private GpuTextureView voxel$lightmap(GpuTextureView bound) {
        return SceneCapture.INSTANCE.particleLightmap(bound);
    }
}
