package dev.voxel.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.util.vma.VmaAllocationInfo;
import org.lwjgl.vulkan.*;

import static dev.voxel.vk.ComputeKernels.check;
import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK12.*;

/** RenderPearl has no storage image usage, so use its VMA allocator directly. */
record StorageImage(long image, long view, long allocation, long allocatedBytes) {
    static StorageImage create(VulkanDevice device, int width, int height, int depth, int format) {
        try (MemoryStack s = MemoryStack.stackPush()) {
            var info = VkImageCreateInfo.calloc(s).sType$Default().imageType(depth > 1 ? VK_IMAGE_TYPE_3D : VK_IMAGE_TYPE_2D).format(format)
                .mipLevels(1).arrayLayers(1).samples(VK_SAMPLE_COUNT_1_BIT)
                .usage(VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT |
                       VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT);
            info.extent().set(width, height, depth);
            var allocation = s.mallocPointer(1);
            var allocInfo = VmaAllocationInfo.calloc(s);
            var handle = s.mallocLong(1);
            var alloc = VmaAllocationCreateInfo.calloc(s).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
            check(vmaCreateImage(device.vma(), info, alloc, handle, allocation, allocInfo), "storage image");
            long image = handle.get(0);
            try {
                var view = VkImageViewCreateInfo.calloc(s).sType$Default().image(image)
                    .viewType(depth > 1 ? VK_IMAGE_VIEW_TYPE_3D : VK_IMAGE_VIEW_TYPE_2D).format(format);
                view.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
                check(vkCreateImageView(device.vkDevice(), view, null, handle), "storage view");
                return new StorageImage(image, handle.get(0), allocation.get(0), allocInfo.size());
            } catch (RuntimeException | Error e) {
                vmaDestroyImage(device.vma(), image, allocation.get(0));
                throw e;
            }
        }
    }

    void initialize(VkCommandBuffer cmd, MemoryStack s, boolean clear) {
        var barrier = VkImageMemoryBarrier.calloc(1, s).sType$Default().image(image)
            .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_GENERAL)
            .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
            .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT | VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
        barrier.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
            VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, null, null, barrier);
        if (clear) {
            vkCmdClearColorImage(cmd, image, VK_IMAGE_LAYOUT_GENERAL, VkClearColorValue.calloc(s), barrier.subresourceRange());
        }
    }

    void destroy(VulkanDevice device) {
        vkDestroyImageView(device.vkDevice(), view, null);
        vmaDestroyImage(device.vma(), image, allocation);
    }
}
