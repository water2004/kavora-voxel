package dev.voxel.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.voxel.HybridRenderer;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LivingEntityRenderer.class)
abstract class AvatarSkinMixin {
    // Vanilla batches even the opaque body with translucent outer skin layers.
    // Give visible players actor depth, motion and shading before optical composition.
    @ModifyReturnValue(method = "getRenderType", at = @At("RETURN"))
    private RenderType voxel$skin(RenderType type, LivingEntityRenderState state, boolean visible,
                                  boolean forced, boolean glowing) {
        if (visible && !forced && state instanceof AvatarRenderState avatar && type != null
                && type.pipeline() == RenderPipelines.ENTITY_TRANSLUCENT && HybridRenderer.INSTANCE.active())
            return RenderTypes.entityCutout(avatar.skin.body().texturePath());
        return type;
    }
}
