package dev.voxel.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanBackend;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import static org.lwjgl.vulkan.VK12.*;
import static org.lwjgl.vulkan.NVCooperativeMatrix.*;

/** Enable the NV feature only in the generated benchmark client. */
@Mixin(VulkanBackend.class)
abstract class NvDeviceMixin {
    @Redirect(method="createDevice(Lcom/mojang/renderpearl/backend/vulkan/init/FeatureSet;Lcom/mojang/renderpearl/backend/vulkan/VulkanPhysicalDevice;)Lorg/lwjgl/vulkan/VkDevice;", at=@At(value="INVOKE", target=
        "Lorg/lwjgl/vulkan/VK12;vkCreateDevice(Lorg/lwjgl/vulkan/VkPhysicalDevice;Lorg/lwjgl/vulkan/VkDeviceCreateInfo;Lorg/lwjgl/vulkan/VkAllocationCallbacks;Lorg/lwjgl/PointerBuffer;)I"))
    private static int voxel$nv(VkPhysicalDevice gpu, VkDeviceCreateInfo info, VkAllocationCallbacks allocator, PointerBuffer out) {
        // Keep the extension name and pNext chain alive until RenderPearl
        // has built LWJGL's capabilities from this same device create info.
        MemoryStack stack = MemoryStack.stackGet();
        var count = stack.ints(0);
        var sub = VkPhysicalDeviceSubgroupProperties.calloc(stack).sType$Default();
        vkGetPhysicalDeviceProperties2(gpu,VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(sub));
        if (sub.subgroupSize()!=32)
            throw new IllegalStateException("The isolated benchmark uses one subgroup of 32 lanes per convolution tile");
        if (Boolean.getBoolean("voxel.haloFma"))
            return vkCreateDevice(gpu,info,allocator,out);
        if (gpu.getCapabilities().vkGetPhysicalDeviceCooperativeMatrixPropertiesNV==0L ||
            vkGetPhysicalDeviceCooperativeMatrixPropertiesNV(gpu,count,null)!=VK_SUCCESS || count.get(0)==0)
            throw new IllegalStateException("NV cooperative matrices are unavailable");
        var matrix = VkPhysicalDeviceCooperativeMatrixFeaturesNV.calloc(stack).sType$Default();
        var core = VkPhysicalDeviceVulkan12Features.calloc(stack).sType$Default().pNext(matrix.address());
        vkGetPhysicalDeviceFeatures2(gpu,VkPhysicalDeviceFeatures2.calloc(stack).sType$Default().pNext(core.address()));
        if (!matrix.cooperativeMatrix() || !core.vulkanMemoryModel() || !core.shaderFloat16())
            throw new IllegalStateException("NV matrices, Vulkan memory model and shaderFloat16 are required");
        var tiles = VkCooperativeMatrixPropertiesNV.calloc(count.get(0),stack);
        for (var prop:tiles) prop.sType$Default();
        boolean found=false;
        if (vkGetPhysicalDeviceCooperativeMatrixPropertiesNV(gpu,count,tiles)==VK_SUCCESS) {
            for (var prop:tiles) {
                if (prop.MSize()==16 && prop.NSize()==16 && prop.KSize()==16 &&
                    prop.AType()==VK_COMPONENT_TYPE_FLOAT16_NV && prop.BType()==VK_COMPONENT_TYPE_FLOAT16_NV &&
                    prop.CType()==VK_COMPONENT_TYPE_FLOAT32_NV && prop.DType()==VK_COMPONENT_TYPE_FLOAT32_NV &&
                    prop.scope()==VK_SCOPE_SUBGROUP_NV) found=true;
            }
        }
        if (!found) throw new IllegalStateException("Unsupported 16x16x16 FP16 -> FP32 matrix operation");
        var names = info.ppEnabledExtensionNames();
        var extensions = stack.mallocPointer(names.remaining()+1);
        for (int i=0; i<names.remaining(); ++i) extensions.put(names.get(i));
        extensions.put(stack.UTF8(VK_NV_COOPERATIVE_MATRIX_EXTENSION_NAME));
        info.ppEnabledExtensionNames(extensions.flip());
        for (var item=VkBaseOutStructure.createSafe(info.pNext());item!=null;item=item.pNext()) {
            if (item.sType()==VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES)
                VkPhysicalDeviceVulkan12Features.create(item.address()).vulkanMemoryModel(true).shaderFloat16(true);
        }
        var feature = VkPhysicalDeviceCooperativeMatrixFeaturesNV.calloc(stack).sType$Default()
            .cooperativeMatrix(true).pNext(info.pNext());
        info.pNext(feature.address());
        System.out.println("HaloRT NV 16x16x16 subgroup matrix enabled, half input, float accumulation");
        return vkCreateDevice(gpu,info,allocator,out);
    }
}
