package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import dev.kavora.shaders.vk.SharedTexture;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Only extend native create descriptors for loader-owned shared textures. */
@Mixin(VulkanGpuTexture.class)
abstract class SharedTextureMixin {
    @ModifyArg(method="<init>", index=1, at=@At(value="INVOKE",target=
            "Lorg/lwjgl/util/vma/Vma;vmaCreateImage(JLorg/lwjgl/vulkan/VkImageCreateInfo;Lorg/lwjgl/util/vma/VmaAllocationCreateInfo;Ljava/nio/LongBuffer;Lorg/lwjgl/PointerBuffer;Lorg/lwjgl/util/vma/VmaAllocationInfo;)I"))
    private VkImageCreateInfo voxel$image(VkImageCreateInfo info) {
        if ((Object)this instanceof SharedTexture image) image.describe(info);
        return info;
    }

    @Mixin(VulkanGpuTextureView.class)
    static abstract class View {
        @ModifyArg(method="<init>", index=1, at=@At(value="INVOKE",target=
                "Lorg/lwjgl/vulkan/VK12;vkCreateImageView(Lorg/lwjgl/vulkan/VkDevice;Lorg/lwjgl/vulkan/VkImageViewCreateInfo;Lorg/lwjgl/vulkan/VkAllocationCallbacks;Ljava/nio/LongBuffer;)I"))
        private VkImageViewCreateInfo voxel$view(VkImageViewCreateInfo info,@Local(argsOnly=true) VulkanGpuTexture texture) {
            if (texture instanceof SharedTexture image) image.describe(info);
            return info;
        }
    }
}
