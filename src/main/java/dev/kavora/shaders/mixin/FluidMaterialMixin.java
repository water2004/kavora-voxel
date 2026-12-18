package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import dev.kavora.shaders.terrain.MeshCapture;
import dev.kavora.shaders.terrain.Surface;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.material.Material;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.builder.ChunkMeshBufferBuilder;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexEncoder;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Sodium emits fluid faces outside BlockRenderer. Use the fluid's own state,
 * including for waterlogged blocks, and preserve Sodium's material bits. */
@Mixin(targets="net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.DefaultFluidRenderer",remap=false)
abstract class FluidMaterialMixin {
    @Unique private final Surface voxel$surface=new Surface();
    @Unique private int voxel$bits;

    @Inject(method="render",at=@At("HEAD"))
    private void voxel$classify(CallbackInfo ci,@Local(argsOnly=true) FluidState fluid) {
        voxel$bits=MeshCapture.attributes()?voxel$surface.bits(fluid.createLegacyBlock()):0;
    }

    @WrapWithCondition(method="writeQuad",at=@At(value="INVOKE",
            target="Lnet/caffeinemc/mods/sodium/client/render/chunk/vertex/builder/ChunkMeshBufferBuilder;push("+
                    "[Lnet/caffeinemc/mods/sodium/client/render/chunk/vertex/format/ChunkVertexEncoder$Vertex;"+
                    "Lnet/caffeinemc/mods/sodium/client/render/chunk/terrain/material/Material;)V"))
    private boolean voxel$pack(ChunkMeshBufferBuilder buffer,ChunkVertexEncoder.Vertex[] vertices,
                               Material material,@Local TextureAtlasSprite sprite) {
        if (!MeshCapture.attributes()) return true;
        buffer.push(vertices,material.bits()|voxel$surface.quadBits(voxel$bits,sprite));
        return false;
    }
}
