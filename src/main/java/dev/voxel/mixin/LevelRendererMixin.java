package dev.voxel.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import static dev.voxel.KavoraVoxel.SHADERS;
import dev.voxel.terrain.SceneCapture;
import dev.voxel.terrain.ActorPass;
import dev.voxel.terrain.ActorMotion;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureManager;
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
    @WrapOperation(method = "blitEntityOutline",
            at = @At(value = "INVOKE",target = "Lcom/mojang/blaze3d/pipeline/RenderTarget;blitAndBlendToTexture(Lcom/mojang/renderpearl/api/textures/GpuTextureView;Lcom/mojang/renderpearl/api/textures/GpuTextureView;)V"))
    private void voxel$outline(RenderTarget outline,
            GpuTextureView colour,
            GpuTextureView depth,
            Operation<Void> draw) {
        var extra = SHADERS.overlayTarget();
        if (extra != null) draw.call(outline,extra.getColorTextureView(),extra.getDepthTextureView());
        draw.call(outline,colour,depth);
    }

    @Shadow @Final private GameRenderer gameRenderer;
    @Shadow protected abstract void executeClassicTransparency(ChunkSectionsToRender chunks, PreparedFrame features, RenderPass pass);

    @Shadow @Final private TextureManager textureManager;
    @Shadow private GpuSampler chunkLayerSampler;

    @Inject(method = "lambda$addMainPass$0", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lcom/mojang/blaze3d/platform/Lighting;setupFor(Lcom/mojang/blaze3d/platform/Lighting$Entry;)V"))
    private void voxel$solid(GpuBufferSlice fog, boolean oit, ChunkSectionsToRender chunks,
                             PreparedFrame features, boolean gizmos, boolean depth, CallbackInfo ci) {
        if (!SceneCapture.INSTANCE.active() || oit) return;
        SceneCapture.INSTANCE.terrain.draw(gameRenderer.mainRenderTarget(), chunks, chunkLayerSampler,
                textureManager.getTexture(TextureAtlas.LOCATION_BLOCKS).getTextureView(), ChunkSectionLayerGroup.OPAQUE);
    }

    @WrapOperation(method = "executeSolid", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;executeSolid(Lcom/mojang/renderpearl/api/commands/RenderPass;)V"))
    private void voxel$solidFeatures(PreparedFrame features, RenderPass pass, Operation<Void> original) {
        var renderer = SceneCapture.INSTANCE;
        if (renderer.active() && renderer.terrain.captured())
            ActorPass.INSTANCE.record(pass, () -> original.call(features, pass));
        else original.call(features, pass);
    }

    @WrapWithCondition(method = {"executeSolid", "executeClassicTransparency"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;renderGroup(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/textures/GpuSampler;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Z)V"))
    private boolean voxel$originalTerrain(ChunkSectionsToRender chunks, ChunkSectionLayerGroup group, RenderPass pass,
                                          GpuSampler sampler, GpuTextureView atlas, boolean wireframe) {
        return !SceneCapture.INSTANCE.terrain.captured();
    }

    @WrapWithCondition(method = "executeClassicTransparency", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;executeTranslucent(Lcom/mojang/renderpearl/api/commands/RenderPass;)V"))
    private boolean voxel$originalFeatures(PreparedFrame features, RenderPass pass) {
        return !SceneCapture.INSTANCE.terrain.captured();
    }

    @WrapWithCondition(method = "executeClassicTransparency", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/WeatherEffectRenderer;render(Lnet/minecraft/client/renderer/state/level/WeatherRenderState;Lcom/mojang/renderpearl/api/commands/RenderPass;)V"))
    private boolean voxel$originalWeather(WeatherEffectRenderer renderer, WeatherRenderState state, RenderPass pass) {
        return !SceneCapture.INSTANCE.replacedWeather();
    }

    // The vanilla main pass combines opaque and translucent draws. Defer only the latter
    // so the copies happen *outside* the render pass and its attachment lifetime.
    @Redirect(method = "lambda$addMainPass$0", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;executeClassicTransparency(Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;Lcom/mojang/renderpearl/api/commands/RenderPass;)V"))
    private void voxel$defer(LevelRenderer instance, ChunkSectionsToRender chunks, PreparedFrame features, RenderPass pass) {
        if (!SceneCapture.INSTANCE.active()) executeClassicTransparency(chunks, features, pass);
    }

    @Inject(method = "lambda$addMainPass$0", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;executeOutline(Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;)V"))
    private void voxel$translucent(GpuBufferSlice fog, boolean oit, ChunkSectionsToRender chunks,
                                   PreparedFrame features, boolean gizmos, boolean depth, CallbackInfo ci) {
        if (!SceneCapture.INSTANCE.active() || oit) return;
        var target = gameRenderer.mainRenderTarget();
        var renderer = SceneCapture.INSTANCE;
        try {
            if (renderer.terrain.captured()) {
                var state = gameRenderer.gameRenderState().levelRenderState;
                if (renderer.hasKeyLight()) ActorPass.INSTANCE.sun.render(state.cameraRenderState.pos, renderer.sunAngle());
                renderer.terrain.recordActors(target.getDepthTextureView());
            }
        } finally {
            ActorMotion.INSTANCE.end();
        }
        renderer.copyOpaque(target);
        if (renderer.terrain.captured()) {
            try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                    () -> "Voxel features", target.getColorTextureView(), Optional.empty(),
                    target.getDepthTextureView(), OptionalDouble.empty())) {
                RenderSystem.bindDefaultUniforms(pass);
                features.executeTranslucent(pass);
            }
            renderer.terrain.draw(target, chunks, chunkLayerSampler,
                    textureManager.getTexture(TextureAtlas.LOCATION_BLOCKS).getTextureView(), ChunkSectionLayerGroup.TRANSLUCENT);
            // Keep weather, late particles, world border and outlines out of the
            // material buffers. All geometry passes have closed at this point.
            SHADERS.shade(gameRenderer);
            target = gameRenderer.mainRenderTarget();
        }
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                () -> "Voxel translucency", target.getColorTextureView(), Optional.empty(),
                target.getDepthTextureView(), OptionalDouble.empty())) {
            RenderSystem.bindDefaultUniforms(pass);
            executeClassicTransparency(chunks, features, pass);
        }
    }
}
