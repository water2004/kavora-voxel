package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import dev.kavora.shaders.vk.DeviceProfile;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import java.util.LinkedHashSet;
import java.util.Set;

/** RenderPearl selects each feature group independently before device creation. */
@Mixin(VulkanFeatureSets.class)
abstract class OptionalFeaturesMixin {
    @ModifyReturnValue(method="optionalFeatureSets", at=@At("RETURN"))
    private static Set<FeatureSet> voxel$optionalFeatures(Set<FeatureSet> original) {
        var features = new LinkedHashSet<>(original);
        features.add(DeviceProfile.MATRICES);
        features.add(DeviceProfile.RAYS);
        features.add(DeviceProfile.TEXTURES);
        features.add(DeviceProfile.INDEPENDENT_BLEND);
        return features;
    }
}
