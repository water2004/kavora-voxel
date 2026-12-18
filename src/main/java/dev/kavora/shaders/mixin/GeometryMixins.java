package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.kavora.shaders.terrain.ActorGeometry;
import net.minecraft.world.item.Item;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.feature.*;
import net.minecraft.client.renderer.feature.phase.SimpleFeatureRenderPhase;
import net.minecraft.client.renderer.feature.phase.TranslucentFeatureRenderPhase;
import net.minecraft.client.renderer.feature.submit.SubmitNode;
import net.minecraft.client.renderer.feature.submit.TranslucentSubmit;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.world.entity.ItemOwner;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ItemModelResolver.class)
abstract class GeometryItemIdMixin {
    @Inject(method="updateForTopItem",at=@At("RETURN"))
    private void voxel$item(ItemStackRenderState state,ItemStack stack,ItemDisplayContext display,
                            Level level,ItemOwner owner,int seed,CallbackInfo ci) {
        ((ActorGeometry.ItemState)state).voxel$item(stack.isEmpty()?null:stack.getItem(),display);
    }
}

@Mixin(ItemStackRenderState.class)
abstract class GeometryItemMixin implements ActorGeometry.ItemState {
    @Unique private Item voxel$source;
    @Unique private ItemDisplayContext voxel$display;

    public void voxel$item(Item item,ItemDisplayContext display) {
        voxel$source=item;
        voxel$display=display;
    }

    @Inject(method="clear",at=@At("HEAD"))
    private void voxel$reset(CallbackInfo ci) { voxel$source=null; }

    // Includes special item models that emit model or custom nodes instead of item quads.
    @WrapMethod(method="submit")
    private void voxel$submit(PoseStack pose,SubmitNodeCollector target,int light,int overlay,int outline,Operation<Void> call) {
        var capture=ActorGeometry.current();
        if (capture==null || voxel$source==null) {
            call.call(pose,target,light,overlay,outline);
            return;
        }
        var previous=capture.push(capture.owner().withItem(voxel$source,voxel$display));
        try {
            call.call(pose,target,light,overlay,outline);
        } finally {
            capture.push(previous);
        }
    }
}

@Mixin(SimpleFeatureRenderPhase.class)
abstract class GeometrySubmitMixin {
    @Inject(method="submit",at=@At("HEAD"))
    private void voxel$associate(SubmitNode node,CallbackInfo ci) {
        var capture=ActorGeometry.current();
        if (capture!=null) capture.associate(node);
    }
}

@Mixin(TranslucentFeatureRenderPhase.class)
abstract class GeometryBlendMixin {
    @Inject(method="submit(Lnet/minecraft/client/renderer/feature/submit/TranslucentSubmit;)V",at=@At("HEAD"))
    private void voxel$associate(TranslucentSubmit node,CallbackInfo ci) {
        var capture=ActorGeometry.current();
        if (capture!=null) capture.associate(node);
    }
}

// The sorted list still contains the original submit objects. An item or
// custom writer may select several materials while emitting one submission.
@Mixin({ModelFeatureRenderer.class,ItemFeatureRenderer.class,BlockModelFeatureRenderer.class,
        MovingBlockFeatureRenderer.class,CustomFeatureRenderer.class})
abstract class GeometryWriterMixin {
    // Replaced group builders can still supply anonymous batch geometry.
    @ModifyExpressionValue(method="buildGroup",require=0,at=@At(value="INVOKE",target="Ljava/util/Iterator;next()Ljava/lang/Object;"))
    private Object voxel$writer(Object value) {
        var capture=ActorGeometry.current();
        if (capture!=null && value instanceof SubmitNode node) capture.writing(node);
        return value;
    }

    @Inject(method="buildGroup",at=@At("RETURN"))
    private void voxel$done(CallbackInfo ci) {
        var capture=ActorGeometry.current();
        if (capture!=null) capture.writing(null);
    }
}

@Mixin(targets="net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer$Group")
abstract class GeometryBatchMixin {
    @Unique private PreparedRenderType voxel$material;

    // Observe the resolved views once. Calling prepare again can produce a
    // different dynamic texture, sampler or transform, even in the same frame.
    @ModifyExpressionValue(method="getOrAddDraw",at=@At(value="INVOKE",target=
            "Lnet/minecraft/client/renderer/rendertype/RenderType;prepare()Lnet/minecraft/client/renderer/rendertype/PreparedRenderType;"))
    private PreparedRenderType voxel$material(PreparedRenderType prepared) {
        voxel$material=prepared;
        return prepared;
    }

    @WrapOperation(method="getVertexBuilder",at=@At(value="INVOKE",target=
            "Lnet/minecraft/client/renderer/StagedVertexBuffer;getVertexBuilder(Lnet/minecraft/client/renderer/StagedVertexBuffer$Draw;)Lcom/mojang/blaze3d/vertex/VertexConsumer;"))
    private VertexConsumer voxel$part(StagedVertexBuffer buffer,StagedVertexBuffer.Draw draw,
                                      Operation<VertexConsumer> call,@Local(argsOnly=true) RenderType type) {
        var consumer=call.call(buffer,draw);
        var capture=ActorGeometry.current();
        if (capture!=null) capture.bind(draw,consumer,type,voxel$material);
        return consumer;
    }
}
