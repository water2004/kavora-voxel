package dev.voxel.test.mixin;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.voxel.test.Capture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = "dev.voxel.frame.FramePipeline")
abstract class InterpolationMixin {
    @Shadow private TextureTarget middle;

    @Inject(method = "compose", at = @At("RETURN"))
    private void capture(CallbackInfoReturnable<GpuTextureView> cir) {
        if (middle != null && cir.getReturnValue() == middle.getColorTextureView())
            Capture.captureInterpolated(middle);
    }
}
