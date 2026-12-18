package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import dev.kavora.shaders.terrain.SceneCapture;
import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.client.renderer.entity.state.ArmedEntityRenderState;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(FirstPersonHandsAndItemsRenderer.class)
abstract class FirstPersonLightMixin {
    @WrapOperation(method = "submitArmWithItem", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/item/ItemStackRenderState;submit(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;III)V"))
    private void voxel$item(ItemStackRenderState item, PoseStack pose, SubmitNodeCollector collector,
                            int light, int overlay, int outline, Operation<Void> submit) {
        var lights = SceneCapture.INSTANCE.held;
        if (lights.sampling(collector)) lights.sample(item, pose);
        if (!lights.probing(collector)) submit.call(item, pose, collector, light, overlay, outline);
    }
}

@Mixin(ItemInHandLayer.class)
abstract class AvatarLightMixin {
    @Inject(method = "submitArmWithItem", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/item/ItemStackRenderState;submit(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;III)V"))
    private void voxel$pose(ArmedEntityRenderState state, ItemStackRenderState item, ItemStack stack,
                            HumanoidArm arm, PoseStack pose, SubmitNodeCollector collector, int light, CallbackInfo ci) {
        if (state instanceof AvatarRenderState avatar && SceneCapture.INSTANCE.active())
            SceneCapture.INSTANCE.held.avatar(avatar.id, arm, item, pose);
    }
}
