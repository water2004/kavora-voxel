package dev.kavora.shaders.test.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.renderpearl.backend.vulkan.VulkanBackend;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import java.util.LinkedHashSet;
import java.util.Set;

/** Exercise actual device creation without KHR ray queries on an RT-capable machine. */
@Mixin(VulkanBackend.class)
abstract class NoRayQueryMixin {
    @ModifyExpressionValue(method = "createDevice(Lcom/mojang/renderpearl/api/device/GpuDebugOptions;)Lcom/mojang/renderpearl/api/device/GpuDevice;",
            at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/backend/vulkan/VulkanFeatureSets;optionalFeatureSets()Ljava/util/Set;"))
    private static Set<FeatureSet> voxeltest$withoutRays(Set<FeatureSet> sets) {
        if (!Boolean.getBoolean("voxel.noRayQuery")) return sets;
        var reduced = new LinkedHashSet<>(sets);
        reduced.removeIf(group -> group.extensions().contains("VK_KHR_ray_query"));
        return reduced;
    }
}
