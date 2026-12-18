package dev.kavora.shaders.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import com.mojang.renderpearl.backend.vulkan.init.VulkanFeature;
import com.mojang.renderpearl.backend.vulkan.init.VulkanPNextStruct;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.util.Set;
import static org.lwjgl.vulkan.KHRCooperativeMatrix.*;
import static org.lwjgl.vulkan.EXTSubgroupSizeControl.VK_EXT_SUBGROUP_SIZE_CONTROL_EXTENSION_NAME;
import static org.lwjgl.vulkan.VK12.*;

/** Requirements of the packed FP16 convolution, independent of GPU vendor. */
public record CooperativeMatrix(int lanes, int m, int n, int k) {
    public static FeatureSet featureSet() {
        var matrix = new VulkanPNextStruct(VkPhysicalDeviceCooperativeMatrixFeaturesKHR.class);
        var groups = new VulkanPNextStruct(VkPhysicalDeviceSubgroupSizeControlFeaturesEXT.class);
        var core = VulkanFeatureSets.VK12_FEATURES_STRUCT;
        return new FeatureSet("Kavora Shaders cooperative matrices", Set.of(VK_KHR_COOPERATIVE_MATRIX_EXTENSION_NAME, VK_EXT_SUBGROUP_SIZE_CONTROL_EXTENSION_NAME),
                Set.of(new VulkanFeature(matrix, "cooperativeMatrix"),
                       new VulkanFeature(core, "shaderFloat16"), new VulkanFeature(core, "vulkanMemoryModel"),
                       new VulkanFeature(core, "vulkanMemoryModelDeviceScope"), new VulkanFeature(groups, "computeFullSubgroups")),
                gpu -> query(gpu) != null);
    }

    static CooperativeMatrix query(VkPhysicalDevice gpu) {
        if (gpu.getCapabilities().vkGetPhysicalDeviceCooperativeMatrixPropertiesKHR == 0) return null;
        try (var s = MemoryStack.stackPush()) {
            var stages = VkPhysicalDeviceCooperativeMatrixPropertiesKHR.calloc(s).sType$Default();
            var sub = VkPhysicalDeviceSubgroupProperties.calloc(s).sType$Default().pNext(stages.address());
            var props = VkPhysicalDeviceProperties2.calloc(s).sType$Default().pNext(sub.address());
            vkGetPhysicalDeviceProperties2(gpu, props);
            if ((stages.cooperativeMatrixSupportedStages() & VK_SHADER_STAGE_COMPUTE_BIT) == 0 ||
                (sub.supportedOperations() & VK_SUBGROUP_FEATURE_SHUFFLE_BIT) == 0 ||
                sub.subgroupSize() < 2 || sub.subgroupSize() > props.properties().limits().maxComputeWorkGroupSize(0))
                return null;
            var count = s.ints(0);
            if (vkGetPhysicalDeviceCooperativeMatrixPropertiesKHR(gpu,count,null)!=VK_SUCCESS || count.get(0)==0)
                return null;
            var all = VkCooperativeMatrixPropertiesKHR.calloc(count.get(0),s);
            for (var op : all) op.sType$Default();
            if (vkGetPhysicalDeviceCooperativeMatrixPropertiesKHR(gpu,count,all)!=VK_SUCCESS) return null;
            // Driver preference order. One dispatch covers 16 pixels. Input
            // and output channels are multiples of 16 in vectors of 8 halves.
            for (var op : all) {
                int m=op.MSize(), n=op.NSize(), k=op.KSize();
                if (op.scope()==VK_SCOPE_SUBGROUP_KHR && !op.saturatingAccumulation() &&
                    op.AType()==VK_COMPONENT_TYPE_FLOAT16_KHR && op.BType()==op.AType() &&
                    op.CType()==VK_COMPONENT_TYPE_FLOAT32_KHR && op.ResultType()==op.CType() &&
                    16%m==0 && 16%n==0 && 16%k==0 && n%8==0 && k%8==0)
                    return new CooperativeMatrix(sub.subgroupSize(),m,n,k);
            }
            return null;
        }
    }
}
