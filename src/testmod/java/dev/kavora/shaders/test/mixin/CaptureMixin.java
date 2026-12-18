package dev.kavora.shaders.test.mixin;

import dev.kavora.shaders.test.Capture;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class CaptureMixin {
    @Inject(method = "tick", at = @At("TAIL"))
    private void voxeltest$tick(CallbackInfo ci) {
        Capture.tick((Minecraft) (Object) this);
    }

    @Inject(method = "renderFrame", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/renderer/GameRenderer;extract(Lnet/minecraft/client/DeltaTracker;Z)V"))
    private void voxeltest$pose(boolean advance, CallbackInfo ci) {
        if (advance) Capture.beforeExtract((Minecraft) (Object) this);
    }

    @Inject(method = "renderFrame", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/renderer/GameRenderer;extract(Lnet/minecraft/client/DeltaTracker;Z)V",
        shift = At.Shift.AFTER))
    private void voxeltest$light(boolean advance, CallbackInfo ci) {
        if (advance) Capture.afterExtract((Minecraft) (Object) this);
    }

    @Inject(method = "renderFrame", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/renderer/GameRenderer;render()V", shift = At.Shift.AFTER))
    private void voxeltest$capture(boolean advance, CallbackInfo ci) {
        if (advance) Capture.afterRender((Minecraft) (Object) this);
    }
}
