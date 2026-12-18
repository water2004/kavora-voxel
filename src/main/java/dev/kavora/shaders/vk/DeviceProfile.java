package dev.kavora.shaders.vk;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import com.mojang.renderpearl.backend.vulkan.init.VulkanFeature;
import com.mojang.renderpearl.backend.vulkan.init.VulkanPNextStruct;
import dev.kavora.sdk.AddonSupport;
import dev.kavora.shaders.mixin.DeviceAccess;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.util.List;
import java.util.Set;

import static dev.kavora.shaders.KavoraShaders.LOG;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_KHR_ACCELERATION_STRUCTURE_EXTENSION_NAME;
import static org.lwjgl.vulkan.KHRDeferredHostOperations.VK_KHR_DEFERRED_HOST_OPERATIONS_EXTENSION_NAME;
import static org.lwjgl.vulkan.KHRRayQuery.VK_KHR_RAY_QUERY_EXTENSION_NAME;
import static org.lwjgl.vulkan.VK12.*;

/** One profile per logical device, including failures specific to that device.
 * RenderPearl negotiates each optional group independently before vkCreateDevice.
 * A physical-device extension list alone does not prove the feature bits were enabled. */
public final class DeviceProfile {
    public interface Owner { DeviceProfile voxel$profile(); }

    public static final FeatureSet MATRICES = CooperativeMatrix.featureSet();
    public static final FeatureSet INDEPENDENT_BLEND=new FeatureSet("Independent attachment blending",Set.of(),
            Set.of(new VulkanFeature(VulkanFeatureSets.VK10_FEATURES_STRUCT,"independentBlend")));
    final boolean independentBlend;
    public static final FeatureSet TEXTURES = new FeatureSet("Kavora Shaders indexed textures",Set.of(),
            Set.of(new VulkanFeature(VulkanFeatureSets.VK12_FEATURES_STRUCT,"runtimeDescriptorArray"),
                    new VulkanFeature(VulkanFeatureSets.VK12_FEATURES_STRUCT,"descriptorBindingVariableDescriptorCount"),
                    new VulkanFeature(VulkanFeatureSets.VK12_FEATURES_STRUCT,"shaderSampledImageArrayNonUniformIndexing")));
    public static final FeatureSet RAYS = new FeatureSet("Kavora Shaders ray queries",
            Set.of(VK_KHR_ACCELERATION_STRUCTURE_EXTENSION_NAME, VK_KHR_RAY_QUERY_EXTENSION_NAME,
                    VK_KHR_DEFERRED_HOST_OPERATIONS_EXTENSION_NAME),
            Set.of(new VulkanFeature(VulkanFeatureSets.VK12_FEATURES_STRUCT, "bufferDeviceAddress"),
                    new VulkanFeature(new VulkanPNextStruct(VkPhysicalDeviceAccelerationStructureFeaturesKHR.class), "accelerationStructure"),
                    new VulkanFeature(new VulkanPNextStruct(VkPhysicalDeviceRayQueryFeaturesKHR.class), "rayQuery")));

    final VulkanDevice backend;
    public VulkanDevice backend() { return backend; }
    record RayLimits(int scratchAlignment, long instances, long primitives) {}
    public final long uniformRange;
    final long storageRange, storageAlignment, allocationLimit;
    final RayLimits rayLimits;
    final int pushDescriptors,maxPushBytes,maxColors,maxStreams,maxAttributes,maxStride,maxAttributeOffset;
    private final long samplers,stageResources;
    final CooperativeMatrix matrix;
    public final List<AddonSupport> addons;
    private final boolean inputFormats, depthBlit, packedInterpolation;
    private volatile Throwable rayFailure;
    private final java.util.Map<String,java.util.function.DoubleSupplier> facts;

    static final String RAY_QUERY = "vulkan.rayQuery";
    static final String BATCH = "compute.matrixBatch";
    static final String INPUTS = "present.inputs";

    public DeviceProfile(VulkanDevice backend, FeatureSet enabled) {
        this.backend = backend;
        VkDevice device = backend.vkDevice();
        var gpu = device.getPhysicalDevice();
        allocationLimit = backend.getDeviceInfo().limits().maxMemoryAllocationSize();
        independentBlend=enabled.contains(INDEPENDENT_BLEND);
        boolean rayQueries = enabled.contains(RAYS) && addressable(device);
        try (var stack = MemoryStack.stackPush()) {
            var push = VkPhysicalDevicePushDescriptorPropertiesKHR.calloc(stack).sType$Default();
            var as = rayQueries ? VkPhysicalDeviceAccelerationStructurePropertiesKHR.calloc(stack).sType$Default() : null;
            if (as != null) push.pNext(as.address());
            var props = VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(push.address());
            vkGetPhysicalDeviceProperties2(gpu, props);
            storageRange = Integer.toUnsignedLong(props.properties().limits().maxStorageBufferRange());
            storageAlignment = props.properties().limits().minStorageBufferOffsetAlignment();
            pushDescriptors = push.maxPushDescriptors();
            var limits=props.properties().limits();
            uniformRange=Integer.toUnsignedLong(limits.maxUniformBufferRange());
            maxPushBytes=limits.maxPushConstantsSize();
            maxColors=limits.maxColorAttachments();
            maxStreams=limits.maxVertexInputBindings();
            maxAttributes=limits.maxVertexInputAttributes();
            maxStride=limits.maxVertexInputBindingStride();
            maxAttributeOffset=limits.maxVertexInputAttributeOffset();
            samplers=enabled.contains(TEXTURES) ? java.util.stream.IntStream.of(
                    limits.maxPerStageDescriptorSamplers(),limits.maxDescriptorSetSamplers(),
                    limits.maxPerStageDescriptorSampledImages(),limits.maxDescriptorSetSampledImages())
                    .mapToLong(Integer::toUnsignedLong).min().orElseThrow() : 0;
            stageResources=Integer.toUnsignedLong(limits.maxPerStageResources());
            rayLimits = as == null ? null : new RayLimits(as.minAccelerationStructureScratchOffsetAlignment(),
                    as.maxInstanceCount(), as.maxPrimitiveCount());
        }
        matrix = enabled.contains(MATRICES) ? CooperativeMatrix.query(gpu) : null;
        LOG.info("Device {} | SSBO range {} MiB | max allocation {} | push descriptors {} | ray queries {} | cooperative matrix {}",
                backend.getDeviceInfo().name(), storageRange >> 20,
                allocationLimit == Long.MAX_VALUE ? "outside signed range" : (allocationLimit >> 20) + " MiB",
                pushDescriptors, rayQueries, matrix);
        addons = AddonSupport.discover(backend, enabled);
        int io = VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT;
        inputFormats = !addons.isEmpty() && format(gpu,VK_FORMAT_R16G16_SFLOAT,io)
                && format(gpu,VK_FORMAT_R8_UNORM,io) && format(gpu,VK_FORMAT_R32_SFLOAT,io)
                && format(gpu,VK_FORMAT_R16G16B16A16_SFLOAT,io | VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK_FORMAT_FEATURE_BLIT_DST_BIT)
                && format(gpu,VK_FORMAT_R8G8B8A8_UNORM,io | VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK_FORMAT_FEATURE_BLIT_DST_BIT);
        depthBlit = inputFormats && format(gpu,VK_FORMAT_D32_SFLOAT,VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK_FORMAT_FEATURE_BLIT_DST_BIT);
        packedInterpolation = inputFormats && format(gpu,VK_FORMAT_B10G11R11_UFLOAT_PACK32,io);
        boolean exports=reconstruction();
        facts=java.util.Map.of(
                RAY_QUERY, () -> rays()?1:0,
                BATCH, () -> matrices()?1:0,
                INPUTS, () -> exports?1:0,
                "vulkan.independentBlend", () -> independentBlend?1:0,
                "vulkan.indexedTextures", () -> samplers>0?1:0,
                "limits.samplers", () -> samplers,
                "limits.storageRange", () -> storageRange,
                "limits.storageAlignment", () -> storageAlignment,
                "limits.pushDescriptors", () -> pushDescriptors,
                "limits.allocation", () -> allocationLimit);
    }

    // Keep room for the graph's own descriptors in set zero. The layout
    // reserves a limit only. Actual allocations follow this frame's views.
    int modelTextureLimit(PackSpec spec) {
        if (samplers==0 || spec.modelTextures.length==0) return 0;
        return Math.clamp(Math.min(samplers-spec.samplerCount(),stageResources-spec.bindings),0,Integer.MAX_VALUE);
    }

    // Unknown optional capabilities are unavailable. Never infer support from
    // a vendor name or from an extension the game did not enable on its device.
    public double property(String key,boolean batch) {
        var read=facts.get(key);
        return read==null || !batch && BATCH.equals(key) ? 0 : read.getAsDouble();
    }

    boolean allows(String[] requires,boolean batch) {
        if (requires!=null) for (var key:requires) if (property(key,batch)==0) return false;
        return true;
    }

    private static boolean format(VkPhysicalDevice gpu, int format, int usage) {
        try (var stack = MemoryStack.stackPush()) {
            var props = VkFormatProperties.calloc(stack);
            vkGetPhysicalDeviceFormatProperties(gpu,format,props);
            return (props.optimalTilingFeatures() & usage) == usage;
        }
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

    boolean reconstruction() {
        return supports(1,false) || supports(2,false) || supports(3,false) || supports(1,true) || supports(2,true);
    }

    public boolean supports(int selection, boolean interpolation) {
        if (selection == 0) return true;
        if (!inputFormats || (!interpolation && !depthBlit) || (interpolation && AddonSupport.packedOutput(selection) && !packedInterpolation))
            return false;
        return addons.stream().anyMatch(a -> a.supports(selection, interpolation));
    }

    /** Includes the one real frame. Disabled or unsupported providers present it alone. */
    public int maxMultiplier(int selection) {
        if (selection != 0 && supports(selection,true)) {
            for (var addon : addons) if (addon.supports(selection,true)) return 1 + addon.maxGenerated();
        }
        return 1;
    }

    public static boolean raysAvailable() {
        var current = of(RenderSystem.tryGetDevice());
        return current != null && current.rays();
    }

    boolean rays() { return rayLimits != null && rayFailure == null; }
    public boolean matrices() { return matrix != null; }

    void disableRays(Throwable reason) {
        rayFailure = reason;
        LOG.warn("Ray queries unavailable, disabling acceleration structures", reason);
    }
}
