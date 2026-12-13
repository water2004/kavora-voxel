package dev.voxel.mixin;

import dev.voxel.HybridRenderer;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class FrameMixin {
    @Inject(method = "renderFrame", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;executePendingTasks()V"))
    private void voxel$begin(CallbackInfo ci) {
        HybridRenderer.INSTANCE.beginFrame();
    }

    @Inject(method = "renderFrame", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/commands/CommandEncoder;submit()V"))
    private void voxel$end(CallbackInfo ci) {
        HybridRenderer.INSTANCE.endFrame();
    }
}
