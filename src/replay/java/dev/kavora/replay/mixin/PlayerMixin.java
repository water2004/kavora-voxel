package dev.kavora.replay.mixin;

import dev.kavora.replay.Replay;
import net.minecraft.client.player.ClientInput;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LocalPlayer.class)
abstract class PlayerMixin {
    @Shadow public ClientInput input;

    // Record the movement bitset before vanilla augments it with auto-jump.
    @Inject(method = "aiStep", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/player/ClientInput;tick()V", shift = At.Shift.AFTER))
    private void replay$input(CallbackInfo ci) {
        Replay.input(input.keyPresses);
    }

    // After vanilla simulation, before its position is sent to the integrated server.
    @Inject(method = "sendChanges", at = @At("HEAD"))
    private void replay$motion(CallbackInfo ci) {
        Replay.motion((LocalPlayer)(Object)this);
    }
}
