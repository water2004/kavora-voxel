package dev.voxel.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.voxel.terrain.ActorPass;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import static dev.voxel.KavoraVoxel.SHADERS;
import dev.voxel.terrain.SceneCapture;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.DebugCrosshairRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.fog.FogData;
import org.joml.Matrix4f;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.systems.RenderSystem;
import java.util.Optional;
import java.util.OptionalDouble;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
    @ModifyReturnValue(method = "mainRenderTarget", at = @At("RETURN"))
    private RenderTarget voxel$world(RenderTarget original) {
        return SHADERS.worldTarget(original);
    }

    // Capture the mutable local before Sodium copies it. Minecraft subsequently appends bob and hurt.
    @ModifyExpressionValue(method = "renderLevel", at = @At(value = "NEW", target = "org/joml/Matrix4f"))
    private Matrix4f voxel$projection(Matrix4f matrix) {
        return SHADERS.beginWorld((GameRenderer)(Object)this, matrix);
    }

    @ModifyArg(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/fog/FogRenderer;updateBuffer(Lnet/minecraft/client/renderer/fog/FogData;)V"))
    private FogData voxel$deferFog(FogData original) {
        if (!SceneCapture.INSTANCE.active()) return original;
        var fog = new FogData();
        fog.color.set(original.color);
        fog.environmentalStart = fog.renderDistanceStart = 100000;
        fog.environmentalEnd = fog.renderDistanceEnd = fog.skyEnd = fog.cloudEnd = 200000;
        return fog;
    }

    @Inject(method = {"lightmap", "levelLightmap"}, at = @At("HEAD"), cancellable = true)
    private void voxel$material(CallbackInfoReturnable<GpuTextureView> cir) {
        if (SceneCapture.INSTANCE.active()) cir.setReturnValue(SceneCapture.INSTANCE.lightmap());
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/GameRenderer;render3dHud(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/OptionsRenderState;Z)V"))
    private void voxel$shade(CallbackInfo ci) {
        SHADERS.endWorld((GameRenderer)(Object)this);
    }

    @WrapOperation(method = "renderItemInHand", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;renderAllFeatures(Lcom/mojang/renderpearl/api/commands/RenderPass;Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;)V"))
    private void voxel$hands(RenderPass pass, FeatureRenderDispatcher.PreparedFrame frame, Operation<Void> draw) {
        ActorPass.INSTANCE.hands.draw(pass, () -> draw.call(pass, frame));
    }

    @Inject(method = "renderItemInHand", at = @At(value = "INVOKE", target =
            "Lcom/mojang/renderpearl/api/commands/CommandEncoder;createRenderPass(Ljava/util/function/Supplier;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Ljava/util/Optional;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Ljava/util/OptionalDouble;)Lcom/mojang/renderpearl/api/commands/RenderPass;"))
    private void voxel$handLayer(CallbackInfo ci, @Local FeatureRenderDispatcher.PreparedFrame frame) {
        voxel$extraLayer(frame,true);
    }

    @Inject(method = "render3dHud", at = @At(value = "INVOKE", target =
            "Lcom/mojang/renderpearl/api/commands/CommandEncoder;createRenderPass(Ljava/util/function/Supplier;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Ljava/util/Optional;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Ljava/util/OptionalDouble;)Lcom/mojang/renderpearl/api/commands/RenderPass;"))
    private void voxel$screenLayer(CallbackInfo ci, @Local FeatureRenderDispatcher.PreparedFrame frame) {
        voxel$extraLayer(frame,false);
    }

    @Unique
    private static void voxel$extraLayer(FeatureRenderDispatcher.PreparedFrame frame, boolean hand) {
        var target = SHADERS.overlayTarget();
        if (target == null) return;
        try (var pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                () -> "Interpolated overlay",target.getColorTextureView(),Optional.empty(),
                target.getDepthTextureView(),OptionalDouble.empty())) {
            RenderSystem.bindDefaultUniforms(pass);
            if (hand) ActorPass.INSTANCE.hands.draw(pass, () -> FeatureRenderDispatcher.renderAllFeatures(pass,frame));
            else FeatureRenderDispatcher.renderAllFeatures(pass,frame);
        }
    }

    @WrapOperation(method = "render3dHud", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/DebugCrosshairRenderer;render(Lnet/minecraft/client/renderer/state/level/CameraRenderState;ILcom/mojang/renderpearl/api/textures/GpuTextureView;Lcom/mojang/renderpearl/api/textures/GpuTextureView;)V"))
    private void voxel$debugCrosshair(DebugCrosshairRenderer renderer, CameraRenderState camera, int scale,
                                      GpuTextureView color, GpuTextureView depth, Operation<Void> draw) {
        var extra = SHADERS.overlayTarget();
        if (extra != null) draw.call(renderer,camera,scale,extra.getColorTextureView(),extra.getDepthTextureView());
        draw.call(renderer,camera,scale,color,depth);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void voxel$close(CallbackInfo ci) {
        SHADERS.close();
    }
}
