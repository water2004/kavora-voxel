package dev.kavora.shaders.mixin;

import static dev.kavora.shaders.KavoraShaders.SHADERS;
import dev.kavora.shaders.frame.FramePresenter;
import com.mojang.renderpearl.api.device.GpuSurface;
import com.mojang.renderpearl.api.device.SurfaceException;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class FrameMixin implements FramePresenter {
    @Shadow private boolean windowSurfaceNeedsReconfiguring;
    @Shadow private boolean surfaceIsInvalid;
    @Shadow @org.spongepowered.asm.mixin.Final private GpuSurface windowSurface;
    @Unique private boolean voxel$reported;

    @ModifyArg(method = "renderFrame", index = 1, at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/device/GpuSurface;blitFromTexture(Lcom/mojang/renderpearl/api/commands/CommandEncoder;Lcom/mojang/renderpearl/api/textures/GpuTextureView;)V"))
    private GpuTextureView voxel$first(GpuTextureView original) {
        return windowSurface.isSuboptimal() ? original : SHADERS.present(original);
    }

    @Override public boolean voxel$presentExtra(VulkanCommandEncoder encoder, GpuTextureView frame) {
        if (!windowSurface.isAcquired() || windowSurface.isSuboptimal()) return false;
        windowSurface.blitFromTexture(com.mojang.blaze3d.systems.RenderSystem.getDevice().createCommandEncoder(),frame);
        ((FramePresenter.Batch)(Object)encoder).voxel$flushSurfaceBlit();
        windowSurface.present();
        try {
            windowSurface.acquireNextTexture();
            if (!voxel$reported) {
                voxel$reported = true;
                dev.kavora.shaders.KavoraShaders.LOG.info("Presented interpolated + real frame via {}",
                        windowSurface.currentConfiguration().orElseThrow().presentMode());
            }
            return !windowSurface.isSuboptimal();
        } catch (SurfaceException changed) {
            surfaceIsInvalid = windowSurfaceNeedsReconfiguring = true;
            return false;
        }
    }

    // Extraction queues Sodium's chunk uploads. Decide which inputs to capture
    // before scheduling workers or accepting their results for this frame.
    @Inject(method = "renderFrame", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/GameRenderer;extract(Lnet/minecraft/client/DeltaTracker;Z)V"))
    private void voxel$begin(CallbackInfo ci) {
        SHADERS.beginFrame();
    }

    @Inject(method = "renderFrame", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/commands/CommandEncoder;submit()V"))
    private void voxel$end(CallbackInfo ci) {
        SHADERS.endFrame();
    }
}
