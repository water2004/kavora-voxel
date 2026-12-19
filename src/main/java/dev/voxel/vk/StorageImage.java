package dev.voxel.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.util.vma.VmaAllocationInfo;
import org.lwjgl.vulkan.*;

import static dev.voxel.vk.VulkanChecks.check;
import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK12.*;

/** VMA images owned by the renderer. Retire on the device timeline. */
public record StorageImage(long image, long view, long allocation, long allocatedBytes) {
    static StorageImage empty(VulkanDevice device, RenderLayout.Format format, boolean volume) {
        int aspect=format.depth?VK_IMAGE_ASPECT_DEPTH_BIT:VK_IMAGE_ASPECT_COLOR_BIT;
        return create(device,1,1,1,RenderResources.format(format),VK_IMAGE_USAGE_TRANSFER_DST_BIT |
                VK_IMAGE_USAGE_SAMPLED_BIT,aspect,1,1,volume);
    }

    public static StorageImage create(VulkanDevice device, int width, int height, int depth, int format) {
        return create(device,width,height,depth,format,VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT |
                VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT,VK_IMAGE_ASPECT_COLOR_BIT,1,1,depth>1);
    }

    static StorageImage target(VulkanDevice device,int w,int h,int d,RenderLayout.Image def,boolean copyOut) {
        int usage=copyOut?VK_IMAGE_USAGE_TRANSFER_SRC_BIT:0;
        if (def.previous>=0) usage|=VK_IMAGE_USAGE_TRANSFER_DST_BIT;
        for (var role:def.usage) usage|=switch(role) {
            case storage -> VK_IMAGE_USAGE_STORAGE_BIT;
            case sampled -> VK_IMAGE_USAGE_SAMPLED_BIT;
            case color -> VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
            case depth -> VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT;
        };
        int aspect=def.format.depth?VK_IMAGE_ASPECT_DEPTH_BIT:VK_IMAGE_ASPECT_COLOR_BIT;
        return create(device,w,h,d,RenderResources.format(def.format),usage,aspect,1,1,def.size.length==3);
    }

    static StorageImage sampled(VulkanDevice device, int width, int height, int depth, int layers, int levels, int format, boolean volume) {
        return create(device,width,height,depth,format,VK_IMAGE_USAGE_TRANSFER_DST_BIT|VK_IMAGE_USAGE_SAMPLED_BIT,
                VK_IMAGE_ASPECT_COLOR_BIT,layers,levels,volume);
    }

    private static StorageImage create(VulkanDevice device, int width, int height, int depth, int format,
                                       int usage, int aspect, int layers, int levels,boolean volume) {
        try (MemoryStack s = MemoryStack.stackPush()) {
            var info = VkImageCreateInfo.calloc(s).sType$Default().imageType(volume ? VK_IMAGE_TYPE_3D : VK_IMAGE_TYPE_2D).format(format)
                .mipLevels(levels).arrayLayers(layers).samples(VK_SAMPLE_COUNT_1_BIT)
                .usage(usage);
            info.extent().set(width, height, depth);
            var allocation = s.mallocPointer(1);
            var allocInfo = VmaAllocationInfo.calloc(s);
            var handle = s.mallocLong(1);
            var alloc = VmaAllocationCreateInfo.calloc(s).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
            check(vmaCreateImage(device.vma(), info, alloc, handle, allocation, allocInfo), "storage image");
            long image = handle.get(0);
            try {
                var view = VkImageViewCreateInfo.calloc(s).sType$Default().image(image)
                    .viewType(volume ? VK_IMAGE_VIEW_TYPE_3D :
                              layers > 1 ? VK_IMAGE_VIEW_TYPE_2D_ARRAY : VK_IMAGE_VIEW_TYPE_2D).format(format);
                view.subresourceRange().aspectMask(aspect).levelCount(levels).layerCount(layers);
                check(vkCreateImageView(device.vkDevice(), view, null, handle), "storage view");
                return new StorageImage(image, handle.get(0), allocation.get(0), allocInfo.size());
            } catch (RuntimeException | Error e) {
                vmaDestroyImage(device.vma(), image, allocation.get(0));
                throw e;
            }
        }
    }

    public void initialize(VkCommandBuffer cmd, MemoryStack s, boolean clear) {
        initialize(cmd,s,clear,VK_IMAGE_ASPECT_COLOR_BIT);
    }

    void initialize(VkCommandBuffer cmd, MemoryStack s, boolean clear, int aspect) {
        var barrier = VkImageMemoryBarrier.calloc(1, s).sType$Default().image(image)
            .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_GENERAL)
            .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
            .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT | VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
        barrier.subresourceRange().aspectMask(aspect).levelCount(VK_REMAINING_MIP_LEVELS).layerCount(VK_REMAINING_ARRAY_LAYERS);
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
            VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, null, null, barrier);
        if (clear) clear(cmd,s,barrier.subresourceRange());
    }

    void clear(VkCommandBuffer cmd, MemoryStack s, VkImageSubresourceRange range) {
        if (range.aspectMask()==VK_IMAGE_ASPECT_DEPTH_BIT)
            vkCmdClearDepthStencilImage(cmd,image,VK_IMAGE_LAYOUT_GENERAL,VkClearDepthStencilValue.calloc(s),range);
        else
            vkCmdClearColorImage(cmd,image,VK_IMAGE_LAYOUT_GENERAL,VkClearColorValue.calloc(s),range);
    }

    public void destroy(VulkanDevice device) {
        vkDestroyImageView(device.vkDevice(), view, null);
        vmaDestroyImage(device.vma(), image, allocation);
    }
}
