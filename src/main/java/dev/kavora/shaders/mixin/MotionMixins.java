package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.renderer.feature.CustomFeatureRenderer;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.device.GpuDevice;
import dev.kavora.shaders.terrain.ActorMotion;
import dev.kavora.shaders.terrain.ActorGeometry;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Track the owner through submission, model assembly and final buffer layout.
@Mixin(EntityRenderState.class)
abstract class MotionStateMixin implements ActorMotion.Identity {
    @Unique private UUID voxel$motionUuid;
    public UUID voxel$uuid() { return voxel$motionUuid; }
    public void voxel$uuid(UUID id) { voxel$motionUuid = id; }
}

@Mixin(EntityRenderer.class)
abstract class MotionIdMixin {
    @Inject(method = "createRenderState(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;", at = @At("RETURN"))
    private void voxel$uuid(Entity entity, float partial, CallbackInfoReturnable<EntityRenderState> result) {
        if (result.getReturnValue() instanceof ActorMotion.Identity id) id.voxel$uuid(entity.getUUID());
    }
}

@Mixin(LevelRenderer.class)
abstract class MotionOwnerMixin {
    @WrapOperation(method="submitEntities", at=@At(value="INVOKE",
            target="Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;submit(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lnet/minecraft/client/renderer/state/level/CameraRenderState;DDDLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V"))
    private void voxel$entity(EntityRenderDispatcher renderer, EntityRenderState state, CameraRenderState camera,
                              double x, double y, double z, PoseStack stack, SubmitNodeCollector collector, Operation<Void> call) {
        var motion = ActorMotion.INSTANCE;
        var geometry=ActorGeometry.current();
        var owner=geometry==null?null:geometry.push(ActorGeometry.Owner.entity(state));
        Object prior = motion.push(state instanceof ActorMotion.Identity id ? id.voxel$uuid() : null);
        try {
            call.call(renderer,state,camera,x,y,z,stack,collector);
        } finally {
            motion.push(prior);
            if (geometry!=null) geometry.push(owner);
        }
    }

    @WrapOperation(method="submitBlockEntities", at=@At(value="INVOKE",
            target="Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher;submit(Lnet/minecraft/client/renderer/blockentity/state/BlockEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V"))
    private void voxel$block(BlockEntityRenderDispatcher renderer, BlockEntityRenderState state,
                             PoseStack stack, SubmitNodeCollector collector, CameraRenderState camera, Operation<Void> call) {
        var motion = ActorMotion.INSTANCE;
        var geometry=ActorGeometry.current();
        var owner=geometry==null?null:geometry.push(ActorGeometry.Owner.block(state));
        Object prior = motion.push(motion.active() ? new ActorMotion.BlockOwner(state.blockPos.asLong(),
                state.blockEntityType) : null);
        try {
            call.call(renderer,state,stack,collector,camera);
        } finally {
            motion.push(prior);
            if (geometry!=null) geometry.push(owner);
        }
    }
}

@Mixin(SubmitNodeCollection.class)
abstract class MotionSubmitMixin {
    @ModifyExpressionValue(method="submitModel", at=@At(value="NEW", ordinal=0,
            target="net/minecraft/client/renderer/feature/ModelFeatureRenderer$Submit"))
    private ModelFeatureRenderer.Submit<?> voxel$bind(ModelFeatureRenderer.Submit<?> submit) {
        ActorMotion.INSTANCE.associate(submit);
        return submit;
    }

    @ModifyExpressionValue(method="submitCustomGeometry", at=@At(value="NEW", ordinal=0,
            target="net/minecraft/client/renderer/feature/CustomFeatureRenderer$Submit"))
    private CustomFeatureRenderer.Submit voxel$custom(CustomFeatureRenderer.Submit submit) {
        ActorMotion.INSTANCE.associate(submit);
        return submit;
    }
}

@Mixin(CustomFeatureRenderer.class)
abstract class MotionCustomMixin {
    @WrapOperation(method="buildGroup", at=@At(value="INVOKE",
            target="Lnet/minecraft/client/renderer/SubmitNodeCollector$CustomGeometryRenderer;render(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lcom/mojang/blaze3d/vertex/VertexConsumer;)V"))
    private void voxel$geometry(SubmitNodeCollector.CustomGeometryRenderer renderer, PoseStack.Pose pose,
                                VertexConsumer builder, Operation<Void> draw, @Local CustomFeatureRenderer.Submit submit) {
        var motion = ActorMotion.INSTANCE;
        motion.startCustom(submit, builder);
        try {
            draw.call(renderer, pose, builder);
        } finally {
            motion.finishModel();
        }
    }
}

@Mixin(ModelFeatureRenderer.class)
abstract class MotionModelMixin {
    @WrapOperation(method="buildGroup", at=@At(value="INVOKE",
            target="Lnet/minecraft/client/renderer/feature/ModelFeatureRenderer;prepareModel(Lnet/minecraft/client/renderer/feature/ModelFeatureRenderer$Submit;)V"))
    private void voxel$model(ModelFeatureRenderer renderer, ModelFeatureRenderer.Submit<?> submit, Operation<Void> call) {
        var motion = ActorMotion.INSTANCE;
        motion.startModel(submit);
        try {
            call.call(renderer,submit);
        } finally {
            motion.finishModel();
        }
    }
}

@Mixin(StagedVertexBuffer.class)
abstract class MotionStagingMixin {
    @Inject(method="getVertexBuilder", at=@At("RETURN"))
    private void voxel$builder(StagedVertexBuffer.Draw draw, CallbackInfoReturnable<VertexConsumer> result) {
        ActorMotion.INSTANCE.bind(draw,result.getReturnValue());
    }

    @Inject(method="uploadDrawsToBuffers", at=@At("HEAD"))
    private void voxel$upload(GpuDevice device, List<StagedVertexBuffer.Draw> draws, GpuBuffer vertexBuffer,
                              GpuBuffer indexBuffer, int vertexSize, int indexSize, CallbackInfo ci) {
        var geometry=ActorGeometry.current();
        if (geometry!=null) geometry.upload(device,draws,vertexBuffer);
        ActorMotion.INSTANCE.upload(device,draws,vertexBuffer,vertexSize);
    }
}
