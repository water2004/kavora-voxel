package dev.kavora.shaders.mixin;

import dev.kavora.shaders.terrain.SceneCapture;
import dev.kavora.shaders.settings.VideoOption;
import dev.kavora.shaders.settings.VideoSettings;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.FlameParticle;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.TorchBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(FlameParticle.class)
abstract class TorchFlameMixin {
    @Unique private BlockPos voxel$origin;
    @Unique private BlockState voxel$torch;

    // Use the spawn point before RisingParticle applies its random offset.
    @Inject(method = "<init>", at = @At("RETURN"))
    private void voxel$source(ClientLevel level, double x, double y, double z, double vx, double vy, double vz,
                              TextureAtlasSprite sprite, CallbackInfo ci) {
        if (vx != 0 || vy != 0 || vz != 0) return;
        var pos = BlockPos.containing(x, y, z);
        var state = level.getBlockState(pos);
        if (state.getBlock() instanceof TorchBlock) {
            voxel$origin = pos;
            voxel$torch = state;
        }
    }

    // Particle extraction follows Sodium's mesh selection for this frame.
    @Inject(method = "getQuadSize", at = @At("HEAD"), cancellable = true)
    private void voxel$visible(float partialTick, CallbackInfoReturnable<Float> cir) {
        if (voxel$origin == null || !VideoSettings.current().on(VideoOption.ENABLED)) return;
        var world = SceneCapture.INSTANCE.localWorld();
        if (world != null && world.presentedState(voxel$origin) != voxel$torch) cir.setReturnValue(0f);
    }
}
