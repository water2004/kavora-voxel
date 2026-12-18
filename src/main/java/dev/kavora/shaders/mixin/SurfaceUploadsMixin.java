package dev.kavora.shaders.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanTransientMemory;
import dev.kavora.shaders.frame.FramePresenter;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import static org.lwjgl.vulkan.VK12.*;

@Mixin(VulkanTransientMemory.class)
abstract class SurfaceUploadsMixin implements FramePresenter.Uploads {
    @Shadow private VkCommandBuffer commandBuffer;

    // This is the first command buffer of every RenderPearl submission.
    // End it without rotating the staging allocators mid-frame.
    @Override public void voxel$sealUploads() {
        try (var stack = MemoryStack.stackPush()) {
            VulkanCommandEncoder.memoryBarrier(commandBuffer,stack);
        }
        int result = vkEndCommandBuffer(commandBuffer);
        if (result != VK_SUCCESS) throw new IllegalStateException("Closing surface uploads returned " + result);
        commandBuffer = null;
    }
}
