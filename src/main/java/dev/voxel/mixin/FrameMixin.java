package dev.voxel.mixin;

import static dev.voxel.KavoraVoxel.SHADERS;
import dev.voxel.frame.FramePresenter;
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

    @Override public void voxel$presentReal(VulkanCommandEncoder encoder, GpuTextureView frame) {
        if (!windowSurface.isAcquired() || windowSurface.isSuboptimal()) return;
        windowSurface.blitFromTexture(com.mojang.blaze3d.systems.RenderSystem.getDevice().createCommandEncoder(),frame);
        ((FramePresenter.Batch)(Object)encoder).voxel$flushSurfaceBlit();
        windowSurface.present();
        try {
            windowSurface.acquireNextTexture();
            if (!voxel$reported) {
                voxel$reported = true;
                dev.voxel.KavoraVoxel.LOG.info("Presented interpolated + real frame via {}",
                        windowSurface.currentConfiguration().orElseThrow().presentMode());
            }
        } catch (SurfaceException changed) {
            surfaceIsInvalid = windowSurfaceNeedsReconfiguring = true;
        }
    }

    // Changing the mesh layout may retire Sodium's staging buffers. Extraction
    // already queues chunk uploads whose fences belong to this frame's submit.
    // Resolve the pack and its inputs before any of those uploads are recorded.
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
