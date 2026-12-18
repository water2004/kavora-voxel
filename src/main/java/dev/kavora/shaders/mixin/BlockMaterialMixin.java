package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import dev.kavora.shaders.terrain.Surface;
import dev.kavora.shaders.terrain.MeshCapture;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer", remap = false)
abstract class BlockMaterialMixin {
    @Unique private final Surface voxel$surface = new Surface();
    @Unique private int voxel$bits;

    @Inject(method = "renderModel", at = @At("HEAD"))
    private void voxel$classify(BlockStateModel model, BlockState state, BlockPos pos, BlockPos origin, CallbackInfo ci) {
        voxel$bits = MeshCapture.attributes() ? voxel$surface.bits(state) : 0;
    }

    @ModifyExpressionValue(method = "bufferQuad", at = @At(value = "INVOKE",
            target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/terrain/material/Material;bits()I"))
    private int voxel$pack(int bits, @Local TextureAtlasSprite atlasSprite) {
        if (!MeshCapture.attributes()) return bits;
        return bits | voxel$surface.quadBits(voxel$bits, atlasSprite);
    }
}
