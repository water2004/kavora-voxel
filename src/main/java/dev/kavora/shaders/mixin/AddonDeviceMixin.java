package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.backend.vulkan.VulkanBackend;
import com.mojang.renderpearl.backend.vulkan.VulkanInstance;
import com.mojang.renderpearl.backend.vulkan.VulkanPhysicalDevice;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import dev.kavora.sdk.AddonSupport;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(VulkanBackend.class)
abstract class AddonDeviceMixin {
    // RenderPearl asks for generic optional groups before selecting a GPU.
    // SDKs need the winner. Merge into the same value passed to both device constructors.
    @ModifyExpressionValue(method = "createDevice(Lcom/mojang/renderpearl/api/device/GpuDebugOptions;)Lcom/mojang/renderpearl/api/device/GpuDevice;",
            at = @At(value = "NEW", target = "com/mojang/renderpearl/backend/vulkan/init/FeatureSet"))
    private FeatureSet voxel$addons(FeatureSet base, @Local VulkanInstance instance, @Local VulkanPhysicalDevice gpu) {
        return AddonSupport.requestDevice(base, gpu.vkPhysicalDevice(), instance.getEnabledExtensions());
    }
}
