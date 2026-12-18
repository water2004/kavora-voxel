package dev.voxel.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.voxel.terrain.MeshCapture;
import dev.voxel.terrain.QuadVertex;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkMeshFormats;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value=ChunkMeshFormats.class,remap=false)
abstract class ChunkFormatMixin {
    @ModifyReturnValue(method="getCurrent", at=@At("RETURN"))
    private static ChunkVertexType voxel$format(ChunkVertexType original) {
        return MeshCapture.midUV() && original==ChunkMeshFormats.COMPACT ? QuadVertex.INSTANCE : original;
    }
}
