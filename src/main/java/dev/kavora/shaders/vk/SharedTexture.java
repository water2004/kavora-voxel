package dev.kavora.shaders.vk;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.backend.vulkan.*;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import static org.lwjgl.vulkan.VK12.*;

/** One RenderPearl-owned allocation for a graph image also sampled by scene
 * shaders. Finish the two native descriptors before RenderPearl allocates
 * them. The device still owns layout initialization and deferred deletion. */
public final class SharedTexture extends VulkanGpuTexture {
    private final int usageFlags, depth;

    private SharedTexture(VulkanDevice device,int w,int h,int d,int layers,int levels,GpuFormat format,int usage,boolean volume) {
        // The VulkanGpuTexture constructor creates the image synchronously.
        this.usageFlags=usage;
        this.depth=volume?d:0;
        super(device,flags(usage),"Shader pack image",format,w,h,layers,levels);
    }

    private static int flags(int usage) {
        int flags=GpuTexture.USAGE_TEXTURE_BINDING;
        if ((usage&VK_IMAGE_USAGE_TRANSFER_DST_BIT)!=0) flags|=GpuTexture.USAGE_COPY_DST;
        if ((usage&VK_IMAGE_USAGE_TRANSFER_SRC_BIT)!=0) flags|=GpuTexture.USAGE_COPY_SRC;
        if ((usage&(VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT|VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT))!=0)
            flags|=GpuTexture.USAGE_RENDER_ATTACHMENT;
        return flags;
    }

    public void describe(VkImageCreateInfo info) {
        info.usage(usageFlags);
        if (depth!=0) {
            info.imageType(VK_IMAGE_TYPE_3D);
            info.extent().depth(depth);
        }
    }

    public void describe(VkImageViewCreateInfo info) {
        if (depth!=0) info.viewType(VK_IMAGE_VIEW_TYPE_3D);
        else if (getDepthOrLayers()>1) {
            info.viewType(VK_IMAGE_VIEW_TYPE_2D_ARRAY);
            info.subresourceRange().layerCount(getDepthOrLayers());
        }
    }

    static StorageImage create(VulkanDevice device,int w,int h,int d,int layers,int levels,int format,int usage,boolean volume) {
        GpuFormat type=null;
        for (var candidate:GpuFormat.values()) if (VulkanConst.toVk(candidate)==format) { type=candidate; break; }
        if (type==null) throw new IllegalArgumentException("No RenderPearl format for "+format);
        var image=new SharedTexture(device,w,h,d,layers,levels,type,usage,volume);
        try (var stack=MemoryStack.stackPush()) {
            var requirements=VkMemoryRequirements.calloc(stack);
            vkGetImageMemoryRequirements(device.vkDevice(),image.vkImage(),requirements);
            var view=(VulkanGpuTextureView)device.createTextureView(image,0,levels);
            return new StorageImage(image.vkImage(),view.vkImageView(),0,requirements.size(),view);
        } catch (RuntimeException|Error error) {
            image.close();
            throw error;
        }
    }
}
