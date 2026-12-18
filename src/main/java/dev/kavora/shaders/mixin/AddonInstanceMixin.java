package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.backend.vulkan.VulkanInstance;
import dev.kavora.sdk.AddonSupport;
import org.lwjgl.vulkan.VkApplicationInfo;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import java.util.Set;

@Mixin(VulkanInstance.class)
abstract class AddonInstanceMixin {
    @Shadow @Final private Set<String> enabledExtensions;

    @ModifyExpressionValue(method = "<init>", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/backend/vulkan/VulkanInstance;getSupportedInstanceExtensions()Ljava/util/Set;"))
    private Set<String> voxel$extensions(Set<String> available, @Local VkApplicationInfo app) {
        AddonSupport.requestInstance(available, enabledExtensions, app);
        return available;
    }
}
