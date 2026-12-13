package dev.voxel.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import dev.voxel.HybridRenderer;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher.PreparedFrame;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
abstract class LevelRendererMixin {
    @Shadow @Final private GameRenderer gameRenderer;
    @Shadow protected abstract void executeClassicTransparency(ChunkSectionsToRender chunks, PreparedFrame features, RenderPass pass);

    // The vanilla main pass combines opaque and translucent draws. Defer only the latter
    // so the copies happen *outside* the render pass and its attachment lifetime.
    @Redirect(method = "lambda$addMainPass$0", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;executeClassicTransparency(Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;Lcom/mojang/renderpearl/api/commands/RenderPass;)V"))
    private void voxel$defer(LevelRenderer instance, ChunkSectionsToRender chunks, PreparedFrame features, RenderPass pass) {
        if (!HybridRenderer.INSTANCE.active()) executeClassicTransparency(chunks, features, pass);
    }

    @Inject(method = "lambda$addMainPass$0", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;executeOutline(Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;)V"))
    private void voxel$translucent(GpuBufferSlice fog, boolean oit, ChunkSectionsToRender chunks,
                                   PreparedFrame features, boolean gizmos, boolean depth, CallbackInfo ci) {
        if (!HybridRenderer.INSTANCE.active() || oit) return;
        var target = gameRenderer.mainRenderTarget();
        HybridRenderer.INSTANCE.copyOpaque(target);
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                () -> "Voxel translucency", target.getColorTextureView(), Optional.empty(),
                target.getDepthTextureView(), OptionalDouble.empty())) {
            RenderSystem.bindDefaultUniforms(pass);
            executeClassicTransparency(chunks, features, pass);
        }
    }
}
