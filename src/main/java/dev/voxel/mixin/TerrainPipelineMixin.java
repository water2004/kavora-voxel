package dev.voxel.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import dev.voxel.terrain.Terrain;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.ShaderChunkRenderer", remap = false)
abstract class TerrainPipelineMixin {
    @ModifyReturnValue(method = "compileProgram", at = @At("RETURN"))
    private RenderPipeline voxel$terrain(RenderPipeline pipeline) {
        return Terrain.pipeline(pipeline);
    }
}
