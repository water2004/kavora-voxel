package dev.voxel.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import dev.voxel.vk.CloudMatrix;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import java.util.LinkedHashSet;
import java.util.Set;

/** RenderPearl negotiates the extension alongside its other optional features. */
@Mixin(VulkanFeatureSets.class)
abstract class CloudFeatureMixin {
    @ModifyReturnValue(method="optionalFeatureSets", at=@At("RETURN"))
    private static Set<FeatureSet> voxel$cloudInference(Set<FeatureSet> original) {
        var features = new LinkedHashSet<>(original);
        features.add(CloudMatrix.featureSet());
        return features;
    }
}
