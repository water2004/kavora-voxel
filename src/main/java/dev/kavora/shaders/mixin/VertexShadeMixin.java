package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import dev.kavora.shaders.terrain.MeshCapture;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder.Vertex;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Each half of Sodium's position fits in 3x10 bits. Its unmodified decoder
 * masks out the top two bits in both words. Store the shade factor there
 * without changing the color, lightmap, stride or fallback rendering.
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.impl.CompactChunkVertex", remap = false)
abstract class VertexShadeMixin {
    @Unique
    private static int voxel$shade(float brightness) {
        if (!MeshCapture.attributes()) return 0;
        // The cardinal factors 1, .8, .6 and .5 are all exactly representable.
        return Math.clamp(Math.round((1 - brightness) * 20), 0, 15);
    }

    @ModifyExpressionValue(method = "lambda$getEncoder$0", at = @At(value = "INVOKE",
            target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/vertex/format/impl/CompactChunkVertex;packPositionHi(III)I"))
    private static int voxel$high(int position, @Local Vertex vertex) {
        return position | voxel$shade(vertex.ao) << 30;
    }

    @ModifyExpressionValue(method = "lambda$getEncoder$0", at = @At(value = "INVOKE",
            target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/vertex/format/impl/CompactChunkVertex;packPositionLo(III)I"))
    private static int voxel$low(int position, @Local Vertex vertex) {
        return position | (voxel$shade(vertex.ao) >>> 2) << 30;
    }
}
