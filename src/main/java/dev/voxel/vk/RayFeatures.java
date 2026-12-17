package dev.voxel.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import com.mojang.renderpearl.backend.vulkan.init.VulkanFeature;
import com.mojang.renderpearl.backend.vulkan.init.VulkanPNextStruct;
import org.lwjgl.vulkan.*;

import java.util.Set;
import static org.lwjgl.vulkan.KHRAccelerationStructure.*;
import static org.lwjgl.vulkan.KHRDeferredHostOperations.*;
import static org.lwjgl.vulkan.KHRRayQuery.*;

/** Vulkan 1.2 supplies buffer device addresses. No ray tracing pipeline or vendor extensions. */
public final class RayFeatures {
    private static volatile boolean available;
    private RayFeatures() {}

    public static FeatureSet optional() {
        return new FeatureSet("Kavora Voxel ray shadows", Set.of(VK_KHR_ACCELERATION_STRUCTURE_EXTENSION_NAME,
                VK_KHR_RAY_QUERY_EXTENSION_NAME, VK_KHR_DEFERRED_HOST_OPERATIONS_EXTENSION_NAME),
                Set.of(new VulkanFeature(VulkanFeatureSets.VK12_FEATURES_STRUCT, "bufferDeviceAddress"),
                       new VulkanFeature(new VulkanPNextStruct(VkPhysicalDeviceAccelerationStructureFeaturesKHR.class), "accelerationStructure"),
                       new VulkanFeature(new VulkanPNextStruct(VkPhysicalDeviceRayQueryFeaturesKHR.class), "rayQuery")));
    }

    public static boolean configure(VkDevice device) {
        var caps = device.getCapabilities();
        available = caps.VK_KHR_acceleration_structure && caps.VK_KHR_ray_query &&
                caps.VK_KHR_deferred_host_operations && caps.vkGetBufferDeviceAddress != 0;
        return available;
    }

    public static boolean available() { return available; }

    static void disable(Throwable reason) {
        available = false;
        dev.voxel.KavoraVoxel.LOG.warn("Ray shadows unavailable, switching to paged shadows", reason);
    }
}
