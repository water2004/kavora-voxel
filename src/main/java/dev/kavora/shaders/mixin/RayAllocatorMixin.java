package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.backend.vulkan.VulkanBackend;
import dev.kavora.shaders.vk.DeviceProfile;
import org.lwjgl.util.vma.VmaAllocatorCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import static org.lwjgl.util.vma.Vma.VMA_ALLOCATOR_CREATE_BUFFER_DEVICE_ADDRESS_BIT;

/** Let VMA set the device-address allocation flag for addressable buffers. */
@Mixin(VulkanBackend.class)
abstract class RayAllocatorMixin {
    @ModifyArg(method = "createVma", at = @At(value = "INVOKE", remap = false,
        target = "Lorg/lwjgl/util/vma/Vma;vmaCreateAllocator(Lorg/lwjgl/util/vma/VmaAllocatorCreateInfo;Lorg/lwjgl/PointerBuffer;)I"), index = 0)
    private static VmaAllocatorCreateInfo voxel$addresses(VmaAllocatorCreateInfo info,
                                                          @Local(argsOnly = true) VkDevice device) {
        if (DeviceProfile.addressable(device)) info.flags(info.flags() | VMA_ALLOCATOR_CREATE_BUFFER_DEVICE_ADDRESS_BIT);
        return info;
    }
}
