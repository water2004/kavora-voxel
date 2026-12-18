package dev.kavora.shaders.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import dev.kavora.shaders.vk.DeviceProfile;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(VulkanDevice.class)
abstract class DeviceProfileMixin implements DeviceProfile.Owner {
    @Shadow @Final private FeatureSet enabledFeatures;
    @Unique private DeviceProfile voxel$profile;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void voxel$created(CallbackInfo ci) {
        voxel$profile = new DeviceProfile((VulkanDevice)(Object)this, enabledFeatures);
    }

    @Override public DeviceProfile voxel$profile() { return voxel$profile; }
}
