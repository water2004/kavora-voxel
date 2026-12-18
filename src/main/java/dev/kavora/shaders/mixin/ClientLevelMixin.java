package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import dev.kavora.shaders.shader.spi.HostSpec.Effect;
import static dev.kavora.shaders.KavoraShaders.SHADERS;
import dev.kavora.shaders.world.VoxelWorld;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientLevel.class)
abstract class ClientLevelMixin implements VoxelWorld.Tracked {
    @Unique private VoxelWorld voxel$observer;

    @Override
    public void voxel$watch(VoxelWorld observer) {
        voxel$observer = observer;
    }

    @Inject(method = "setBlocksDirty", at = @At("HEAD"))
    private void voxel$block(BlockPos pos, BlockState oldState, BlockState state, CallbackInfo ci) {
        if (voxel$observer != null)
            voxel$observer.blockChanged(pos, oldState, state);
    }

    // Replace only the blue rain sprite. Leave weather sounds, smoke
    // over hot surfaces and any particles unrelated to weather intact.
    @WrapWithCondition(method = "tickWeatherEffects", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientLevel;addParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V"))
    private boolean voxel$rainSprite(ClientLevel level, ParticleOptions particle, double x, double y, double z,
                                     double vx, double vy, double vz) {
        return particle != ParticleTypes.RAIN || !SHADERS.owns(Effect.RAIN_SPLASH,level);
    }

    @Inject(method = "unload", at = @At("HEAD"))
    private void voxel$unloaded(LevelChunk chunk, CallbackInfo ci) {
        if (voxel$observer != null) voxel$observer.chunkUnloaded(chunk);
    }

    @Inject(method = "onChunkLoaded", at = @At("HEAD"))
    private void voxel$loaded(ChunkPos pos, CallbackInfo ci) {
        if (voxel$observer != null) voxel$observer.chunkLoaded(pos);
    }

    @Inject(method = "setSectionDirtyWithNeighbors", at = @At("HEAD"))
    private void voxel$sky(int x, int y, int z, CallbackInfo ci) {
        if (voxel$observer != null) voxel$observer.skyChanged(x, y, z);
    }
}
