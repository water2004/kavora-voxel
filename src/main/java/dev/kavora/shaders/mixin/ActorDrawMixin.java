package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.injector.ModifyReceiver;
import com.mojang.renderpearl.api.commands.RenderPass;
import dev.kavora.shaders.terrain.ActorPass;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(RenderTypeFeatureRenderer.class)
abstract class ActorDrawMixin {
    @ModifyReceiver(method = "executeGroup", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/rendertype/PreparedRenderType;drawFromBuffer(Lnet/minecraft/client/renderer/StagedVertexBuffer$ExecuteInfo;Lcom/mojang/renderpearl/api/commands/RenderPass;)V"))
    private PreparedRenderType voxel$actor(PreparedRenderType type, StagedVertexBuffer.ExecuteInfo info, RenderPass pass) {
        return ActorPass.INSTANCE.capture(type, info, pass);
    }
}
