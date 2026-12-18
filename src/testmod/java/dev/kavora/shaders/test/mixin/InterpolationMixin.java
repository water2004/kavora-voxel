package dev.kavora.shaders.test.mixin;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.kavora.shaders.test.Capture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = "dev.kavora.shaders.frame.PresentationBatch")
abstract class InterpolationMixin {
    @Shadow abstract java.util.List<TextureTarget> targets();

    @Inject(method = "compose", at = @At("RETURN"))
    private void capture(CallbackInfoReturnable<GpuTextureView> cir) {
        Capture.captureInterpolated(targets());
    }
}
