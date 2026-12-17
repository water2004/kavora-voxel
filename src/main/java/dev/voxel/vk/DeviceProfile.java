package dev.voxel.vk;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import com.mojang.renderpearl.backend.vulkan.init.VulkanFeature;
import com.mojang.renderpearl.backend.vulkan.init.VulkanPNextStruct;
import dev.voxel.mixin.DeviceAccess;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.util.Set;

import static dev.voxel.KavoraVoxel.LOG;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_KHR_ACCELERATION_STRUCTURE_EXTENSION_NAME;
import static org.lwjgl.vulkan.KHRDeferredHostOperations.VK_KHR_DEFERRED_HOST_OPERATIONS_EXTENSION_NAME;
import static org.lwjgl.vulkan.KHRRayQuery.VK_KHR_RAY_QUERY_EXTENSION_NAME;
import static org.lwjgl.vulkan.VK12.*;

/** One profile per logical device, including failures specific to that device.
 * RenderPearl negotiates each optional group independently before vkCreateDevice.
 * A physical-device extension list alone does not prove the feature bits were enabled. */
public final class DeviceProfile {
    public interface Owner { DeviceProfile voxel$profile(); }

    public static final FeatureSet CLOUDS = CloudMatrix.featureSet();
    public static final FeatureSet RAYS = new FeatureSet("Kavora Voxel ray shadows",
            Set.of(VK_KHR_ACCELERATION_STRUCTURE_EXTENSION_NAME, VK_KHR_RAY_QUERY_EXTENSION_NAME,
                    VK_KHR_DEFERRED_HOST_OPERATIONS_EXTENSION_NAME),
            Set.of(new VulkanFeature(VulkanFeatureSets.VK12_FEATURES_STRUCT, "bufferDeviceAddress"),
                    new VulkanFeature(new VulkanPNextStruct(VkPhysicalDeviceAccelerationStructureFeaturesKHR.class), "accelerationStructure"),
                    new VulkanFeature(new VulkanPNextStruct(VkPhysicalDeviceRayQueryFeaturesKHR.class), "rayQuery")));

    final VulkanDevice backend;
    final long storageRange, allocationLimit;
    final int pushDescriptors;
    final CloudMatrix matrix;
    private final boolean rayQueries;
    private volatile Throwable rayFailure, cloudFailure;

    public DeviceProfile(VulkanDevice backend, FeatureSet enabled) {
        this.backend = backend;
        VkDevice device = backend.vkDevice();
        var gpu = device.getPhysicalDevice();
        allocationLimit = backend.getDeviceInfo().limits().maxMemoryAllocationSize();
        try (var stack = MemoryStack.stackPush()) {
            var push = VkPhysicalDevicePushDescriptorPropertiesKHR.calloc(stack).sType$Default();
            var props = VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(push.address());
            vkGetPhysicalDeviceProperties2(gpu, props);
            storageRange = Integer.toUnsignedLong(props.properties().limits().maxStorageBufferRange());
            pushDescriptors = push.maxPushDescriptors();
        }
        rayQueries = enabled.contains(RAYS) && addressable(device);
        matrix = enabled.contains(CLOUDS) ? CloudMatrix.query(gpu) : null;
        LOG.info("Device {} | SSBO range {} MiB | max allocation {} | push descriptors {} | ray queries {} | cloud matrix {}",
                backend.getDeviceInfo().name(), storageRange >> 20,
                allocationLimit == Long.MAX_VALUE ? ">= Long.MAX_VALUE" : (allocationLimit >> 20) + " MiB",
                pushDescriptors, rayQueries, matrix);
    }

    // VMA is created before the RenderPearl device object exists.
    public static boolean addressable(VkDevice device) {
        var caps = device.getCapabilities();
        return caps.VK_KHR_acceleration_structure && caps.VK_KHR_ray_query &&
                caps.VK_KHR_deferred_host_operations && caps.vkGetBufferDeviceAddress != 0;
    }

    public static DeviceProfile of(GpuDevice gpu) {
        return gpu instanceof DeviceAccess access && access.voxel$backend() instanceof Owner owner
                ? owner.voxel$profile() : null;
    }

    public static boolean raysAvailable() {
        var current = of(RenderSystem.tryGetDevice());
        return current != null && current.rays();
    }

    boolean rays() { return rayQueries && rayFailure == null; }
    public boolean clouds() { return matrix != null && cloudFailure == null; }

    void disableRays(Throwable reason) {
        rayFailure = reason;
        LOG.warn("Ray shadows unavailable on this device, switching to paged shadows", reason);
    }

    void disableClouds(Throwable reason) {
        cloudFailure = reason;
        LOG.warn("Cloud inference unavailable on this device, switching to two-stream illumination", reason);
    }
}
