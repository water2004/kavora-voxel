package dev.voxel.mixin;

import dev.voxel.vk.RayMeshes;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.caffeinemc.mods.sodium.client.render.chunk.UniformBufferManager;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.BuilderTaskOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Collection;

// Sodium has already discarded superseded worker results at this point.
// A transparent-index re-sort changes no geometry and requires no BLAS.
@Mixin(value = RenderRegionManager.class, remap = false)
abstract class RayUploadMixin {
    @Inject(method = "uploadResults(Ljava/util/Collection;Lnet/caffeinemc/mods/sodium/client/render/chunk/UniformBufferManager;)V",
            at = @At("HEAD"))
    private void voxel$upload(Collection<BuilderTaskOutput> results, UniformBufferManager uniforms, CallbackInfo ci) {
        if (RayMeshes.enabled()) for (var result : results)
            if (result instanceof ChunkBuildOutput mesh) RayMeshes.upload(mesh);
    }
}

@Mixin(value = RenderSectionManager.class, remap = false)
abstract class RaySectionMixin {
    @Inject(method = "onSectionRemoved", at = @At("HEAD"))
    private void voxel$remove(int x, int y, int z, CallbackInfo ci) {
        RayMeshes.remove(x, y, z);
    }

    @Inject(method = "destroy", at = @At("HEAD"))
    private void voxel$destroy(CallbackInfo ci) {
        RayMeshes.reset();
    }
}
