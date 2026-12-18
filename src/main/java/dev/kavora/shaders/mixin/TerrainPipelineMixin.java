package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import dev.kavora.shaders.terrain.Terrain;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexType;
import net.minecraft.client.renderer.oit.OitPipelineSet;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.ShaderChunkRenderer", remap = false)
abstract class TerrainPipelineMixin {
    @Shadow @Final private static Map<TerrainRenderPass,RenderPipeline> programs;
    @Shadow @Final private static Map<TerrainRenderPass,OitPipelineSet> oitPrograms;
    @Unique private static VertexFormat voxel$cachedFormat;

    // Sodium caches programs by pass across renderer reloads, without a format key.
    @Inject(method="<init>", at=@At("RETURN"))
    private void voxel$layout(ChunkVertexType type, CallbackInfo ci) {
        var format=type.getVertexFormat();
        if (voxel$cachedFormat!=null && voxel$cachedFormat!=format) {
            programs.clear();
            oitPrograms.clear();
        }
        voxel$cachedFormat=format;
    }

    @ModifyReturnValue(method = "compileProgram", at = @At("RETURN"))
    private RenderPipeline voxel$terrain(RenderPipeline pipeline) {
        return Terrain.pipeline(pipeline);
    }
}
