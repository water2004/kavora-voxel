package dev.voxel.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.caffeinemc.mods.sodium.client.util.SodiumChunkSection;
import com.mojang.renderpearl.api.commands.RenderPass;
import static dev.voxel.KavoraVoxel.SHADERS;
import dev.voxel.terrain.SceneCapture;
import dev.voxel.terrain.ActorPass;
import org.joml.Vector4f;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher.PreparedFrame;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.Unique;

@Mixin(LevelRenderer.class)
abstract class LevelRendererMixin {
    @WrapOperation(method = "blitEntityOutline",
            at = @At(value = "INVOKE",target = "Lcom/mojang/blaze3d/pipeline/RenderTarget;blitAndBlendToTexture(Lcom/mojang/renderpearl/api/textures/GpuTextureView;Lcom/mojang/renderpearl/api/textures/GpuTextureView;)V"))
    private void voxel$outline(RenderTarget outline,
            GpuTextureView colour,
            GpuTextureView depth,
            Operation<Void> draw) {
        var extra = SHADERS.overlayTarget(colour);
        if (extra != null) draw.call(outline,extra.getColorTextureView(),extra.getDepthTextureView());
        draw.call(outline,colour,depth);
    }

    @Shadow @Final private GameRenderer gameRenderer;
    // Keep the owning try-with-resources slot and the callee's argument in sync.
    // Each group runs in the original call chain, including third-party wrappers.
    @Unique private LocalRef<RenderPass> voxel$main;

    @WrapOperation(method = "lambda$addMainPass$0", at = {
            @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;executeSolid(Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;Lcom/mojang/renderpearl/api/commands/RenderPass;)V"),
            @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;executeClassicTransparency(Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;Lcom/mojang/renderpearl/api/commands/RenderPass;)V")
    })
    private void voxel$features(LevelRenderer renderer, ChunkSectionsToRender chunks, PreparedFrame features,
                                RenderPass pass, Operation<Void> original, @Local LocalRef<RenderPass> main) {
        var scene = SceneCapture.INSTANCE;
        if (!scene.active() || !(chunks instanceof SodiumChunkSection) || voxel$main != null) {
            original.call(renderer, chunks, features, pass);
            return;
        }
        voxel$main = main;
        try {
            if (scene.terrain.captured()) {
                pass.close();
                var target = scene.finishOpaque(gameRenderer);
                pass = voxel$resume("Translucent features", target, target != gameRenderer.mainRenderTarget());
            }
            original.call(renderer, chunks, features, pass);
        } finally {
            voxel$main = null;
        }
    }

    @Unique
    private RenderPass voxel$resume(String label, RenderTarget target, boolean clear) {
        var pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> label,
                target.getColorTextureView(), clear ? Optional.of(new Vector4f(0f)) : Optional.empty(),
                target.getDepthTextureView(), OptionalDouble.empty());
        voxel$main.set(pass);
        RenderSystem.bindDefaultUniforms(pass);
        return pass;
    }

    @WrapOperation(method = "executeSolid", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;executeSolid(Lcom/mojang/renderpearl/api/commands/RenderPass;)V"))
    private void voxel$solidFeatures(PreparedFrame features, RenderPass pass, Operation<Void> original) {
        var renderer = SceneCapture.INSTANCE;
        if (voxel$main != null && voxel$main.get() == pass && renderer.terrain.captured())
            ActorPass.INSTANCE.record(pass, () -> original.call(features, pass));
        else original.call(features, pass);
    }

    @WrapOperation(method = {"executeSolid", "executeClassicTransparency"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;renderGroup(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/textures/GpuSampler;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Z)V"))
    private void voxel$terrain(ChunkSectionsToRender chunks, ChunkSectionLayerGroup group, RenderPass pass,
                               GpuSampler sampler, GpuTextureView atlas, boolean wireframe, Operation<Void> original,
                               @Local(argsOnly = true) LocalRef<RenderPass> current) {
        if (voxel$main == null || voxel$main.get() != pass) {
            original.call(chunks, group, pass, sampler, atlas, wireframe);
            return;
        }
        pass.close();
        SceneCapture.INSTANCE.terrain.draw(gameRenderer.mainRenderTarget(), group,
                mrt -> original.call(chunks, group, mrt, sampler, atlas, wireframe));
        boolean late = group == ChunkSectionLayerGroup.TRANSLUCENT;
        if (late) SHADERS.shade(gameRenderer);
        current.set(voxel$resume(late ? "Late features" : "Solid features", gameRenderer.mainRenderTarget(), false));
    }

    @WrapWithCondition(method = "executeClassicTransparency", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/WeatherEffectRenderer;render(Lnet/minecraft/client/renderer/state/level/WeatherRenderState;Lcom/mojang/renderpearl/api/commands/RenderPass;)V"))
    private boolean voxel$originalWeather(WeatherEffectRenderer renderer, WeatherRenderState state, RenderPass pass) {
        return !SceneCapture.INSTANCE.replacedWeather();
    }
}
