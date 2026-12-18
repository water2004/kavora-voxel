package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.kavora.shaders.terrain.ActorPass;
import dev.kavora.shaders.terrain.DynamicScene;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.state.level.FirstPersonHandsAndItemsRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import static dev.kavora.shaders.KavoraShaders.SHADERS;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.DebugCrosshairRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
    @ModifyReturnValue(method = "mainRenderTarget", at = @At("RETURN"))
    private RenderTarget voxel$world(RenderTarget original) {
        return SHADERS.worldTarget(original);
    }

    // Capture the mutable local before Sodium copies it. Minecraft subsequently appends bob and hurt.
    @ModifyExpressionValue(method = "renderLevel", at = @At(value = "NEW", target = "(Lorg/joml/Matrix4fc;)Lorg/joml/Matrix4f;"))
    private Matrix4f voxel$projection(Matrix4f matrix) {
        return SHADERS.beginWorld((GameRenderer)(Object)this, matrix);
    }

    @Inject(method="renderLevel",at=@At(value="INVOKE",target=
            "Lnet/minecraft/client/renderer/LevelRenderer;render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Lorg/joml/Vector4f;ZZ)V"))
    private void voxel$prepare(CallbackInfo ci,@Local PoseStack bob) {
        DynamicScene.prepare((GameRenderer)(Object)this,bob);
    }

    @WrapOperation(method="renderItemInHand",at=@At(value="INVOKE",target=
            "Lnet/minecraft/client/renderer/FirstPersonHandsAndItemsRenderer;submitHandsWithItems(FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/level/FirstPersonHandsAndItemsRenderState;)V"))
    private void voxel$submit(FirstPersonHandsAndItemsRenderer renderer,float time,PoseStack pose,
                              SubmitNodeCollector nodes,PlayerRenderState player,FirstPersonHandsAndItemsRenderState hands,
                              Operation<Void> call) {
        if (!DynamicScene.hasViewFrame()) call.call(renderer,time,pose,nodes,player,hands);
    }

    @WrapOperation(method="renderItemInHand",at=@At(value="INVOKE",target=
            "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;prepareFrame(Lnet/minecraft/client/renderer/SubmitNodeStorage;)Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;"))
    private FeatureRenderDispatcher.PreparedFrame voxel$prepared(FeatureRenderDispatcher dispatcher,
            SubmitNodeStorage storage,Operation<FeatureRenderDispatcher.PreparedFrame> call) {
        return DynamicScene.hasViewFrame()?DynamicScene.takeViewFrame():call.call(dispatcher,storage);
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/GameRenderer;render3dHud(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/OptionsRenderState;Z)V"))
    private void voxel$shade(CallbackInfo ci) {
        SHADERS.endWorld((GameRenderer)(Object)this);
    }

    @WrapOperation(method="render3dHud",at=@At(value="INVOKE",target=
            "Lnet/minecraft/client/renderer/GameRenderer;renderItemInHand(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lcom/mojang/renderpearl/api/textures/GpuTextureView;)V"))
    private void voxel$handLayer(GameRenderer renderer,CameraRenderState camera,PlayerRenderState player,
                                 GpuTextureView depth,Operation<Void> draw) {
        if (!ActorPass.INSTANCE.hands.restoreDepth(depth)) draw.call(renderer,camera,player,depth);
    }

    @WrapOperation(method = "renderItemInHand", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;renderAllFeatures(Lcom/mojang/renderpearl/api/commands/RenderPass;Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;)V"))
    private void voxel$hands(RenderPass pass, FeatureRenderDispatcher.PreparedFrame frame, Operation<Void> draw) {
        ActorPass.INSTANCE.hands.draw(pass, () -> draw.call(pass, frame));
    }

    @ModifyArg(method = {"renderItemInHand", "render3dHud"}, index = 1, at = @At(value = "INVOKE", target =
            "Lcom/mojang/renderpearl/api/commands/CommandEncoder;createRenderPass(Ljava/util/function/Supplier;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Ljava/util/Optional;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Ljava/util/OptionalDouble;)Lcom/mojang/renderpearl/api/commands/RenderPass;"))
    private GpuTextureView voxel$foreground(GpuTextureView original) {
        return SHADERS.foregroundTarget(original);
    }

    @Inject(method = "render3dHud", at = @At(value = "INVOKE", target =
            "Lcom/mojang/blaze3d/systems/RenderSystem;setShaderFog(Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;)V"))
    private void voxel$compositeForeground(CallbackInfo ci) {
        SHADERS.finishForeground();
    }

    @WrapOperation(method = "render3dHud", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/DebugCrosshairRenderer;render(Lnet/minecraft/client/renderer/state/level/CameraRenderState;ILcom/mojang/renderpearl/api/textures/GpuTextureView;Lcom/mojang/renderpearl/api/textures/GpuTextureView;)V"))
    private void voxel$debugCrosshair(DebugCrosshairRenderer renderer, CameraRenderState camera, int scale,
                                      GpuTextureView color, GpuTextureView depth, Operation<Void> draw) {
        for (var extra : SHADERS.overlayTargets(color))
            draw.call(renderer,camera,scale,extra.getColorTextureView(),extra.getDepthTextureView());
        draw.call(renderer,camera,scale,color,depth);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void voxel$close(CallbackInfo ci) {
        SHADERS.close();
    }
}
