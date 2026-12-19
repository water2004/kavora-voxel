package dev.kavora.replay.mixin;

import dev.kavora.replay.Replay;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class ClientMixin {
    @Inject(method = "handleKeybinds", at = @At("HEAD"))
    private void replay$actions(CallbackInfo ci) {
        Replay.actions((Minecraft)(Object)this);
    }

    // MouseHandler has applied sensitivity, inversion, zoom and smoothing by now.
    @Inject(method = "renderFrame", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/GameRenderer;update(Lnet/minecraft/client/DeltaTracker;)V"))
    private void replay$view(boolean advance, CallbackInfo ci) {
        if (advance) Replay.view((Minecraft)(Object)this);
    }

    @Inject(method = "renderFrame", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/GameRenderer;render()V", shift = At.Shift.AFTER))
    private void replay$marker(boolean advance, CallbackInfo ci) {
        if (advance) Replay.afterRender((Minecraft)(Object)this);
    }
}
