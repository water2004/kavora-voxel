package dev.voxel.mixin;

import dev.voxel.world.VoxelWorld;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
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
        if (voxel$observer != null) voxel$observer.blockChanged(pos);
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
