package dev.kavora.shaders.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSurface;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import dev.kavora.shaders.vk.DeviceProfile;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.Slice;

@Mixin(VulkanGpuSurface.class)
abstract class SurfaceAcquireMixin {
    // Acquire semaphores are retired per logical submit. Reserve all presents
    // of each in-flight frame. RenderPearl owns creation and destruction for
    // the entire array. Present semaphores stay indexed by swapchain image.
    @ModifyConstant(method = "<init>", constant = @Constant(intValue = VulkanCommandEncoder.MAX_SUBMITS_IN_FLIGHT),
        slice = @Slice(to = @At(value = "FIELD", target = "Lcom/mojang/renderpearl/backend/vulkan/VulkanGpuSurface;acquireSemaphores:[J")))
    private int voxel$acquires(int inFlight, VulkanDevice device, long windowHandle) {
        var profile = ((DeviceProfile.Owner)(Object)device).voxel$profile();
        int multiplier = 1;
        for (var addon : profile.addons) multiplier = Math.max(multiplier, 1 + addon.maxGenerated());
        return Math.multiplyExact(multiplier,inFlight);
    }
}
