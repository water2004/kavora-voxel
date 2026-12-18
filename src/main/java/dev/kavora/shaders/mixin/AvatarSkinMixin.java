package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.kavora.shaders.terrain.SceneCapture;
import dev.kavora.shaders.terrain.ActorPass;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LivingEntityRenderer.class)
abstract class AvatarSkinMixin {
    // Vanilla batches even the opaque body with translucent outer skin layers.
    // Give visible players actor depth, motion and shading before optical composition.
    @ModifyReturnValue(method = "getRenderType", at = @At("RETURN"))
    private RenderType voxel$skin(RenderType type, LivingEntityRenderState state, boolean visible,
                                  boolean forced, boolean glowing) {
        if (!visible || forced || !(state instanceof AvatarRenderState avatar) || !SceneCapture.INSTANCE.active() || !ActorPass.INSTANCE.capturesActors())
            return type;
        // A shared pipeline says nothing about the texture, blend layers or custom
        // uniforms chosen by another renderer. Split only the canonical body.
        var texture = avatar.skin.body().texturePath();
        return type == RenderTypes.entityTranslucent(texture) ? ActorPass.INSTANCE.skin(texture) : type;
    }
}
