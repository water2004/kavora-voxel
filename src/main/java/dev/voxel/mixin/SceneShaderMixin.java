package dev.voxel.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderSource;
import dev.voxel.terrain.SceneShaders;
import java.util.Map;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Only cache misses need source selection. Vanilla compilation and includes stay intact. */
@Mixin(PipelineCache.class)
abstract class SceneShaderMixin {
    @Shadow @Final private Map<RenderPipeline,CompiledRenderPipeline> cache;

    @Inject(method="clear",at=@At("RETURN"))
    private void voxel$forgetPipelines(CallbackInfo ci) {
        SceneShaders.cleared(cache);
    }

    @ModifyArg(method="get",index=1,at=@At(value="INVOKE",target=
        "Lcom/mojang/renderpearl/api/device/GpuDevice;compilePipeline(Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;Lcom/mojang/renderpearl/api/pipeline/ShaderSource;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;"))
    private ShaderSource voxel$select(ShaderSource game,@Local(argsOnly=true) RenderPipeline pipeline) {
        return SceneShaders.source(pipeline,game,cache);
    }
}
