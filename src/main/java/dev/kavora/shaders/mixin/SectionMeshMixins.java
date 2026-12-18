package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.kavora.shaders.KavoraShaders;
import dev.kavora.shaders.shader.spi.HostSpec;
import dev.kavora.shaders.terrain.SceneCapture;
import dev.kavora.shaders.terrain.MeshCapture;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSection;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.caffeinemc.mods.sodium.client.render.chunk.UniformBufferManager;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.BuilderTaskOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.occlusion.SectionTree;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegionManager;
import net.caffeinemc.mods.sodium.client.render.viewport.Viewport;
import net.caffeinemc.mods.sodium.client.util.FogParameters;
import net.minecraft.client.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Collection;

// Sodium has already discarded superseded worker results at this point.
// A transparent-index re-sort changes no geometry and requires no BLAS.
@Mixin(value = RenderRegionManager.class, remap = false)
abstract class SectionUploadMixin {
    @Inject(method = "uploadResults(Ljava/util/Collection;Lnet/caffeinemc/mods/sodium/client/render/chunk/UniformBufferManager;)V",
            at = @At("HEAD"))
    private void voxel$upload(Collection<BuilderTaskOutput> results, UniformBufferManager uniforms, CallbackInfo ci) {
        var world = SceneCapture.INSTANCE.localWorld();
        if (world == null && !MeshCapture.active() && !MeshCapture.attributes()) return;
        for (var result : results) {
            if (!(result instanceof ChunkBuildOutput mesh) || !MeshCapture.ready(mesh)) continue;
            var section = mesh.section;
            if (world != null) world.meshUploaded(section.getChunkX(), section.getChunkY(), section.getChunkZ(), mesh.chunkCaptureTime);
            MeshCapture.upload(mesh);
        }
    }
}

@Mixin(value = RenderSectionManager.class, remap = false)
abstract class SectionMeshMixin {
    @Shadow private SectionTree renderTree;
    @Shadow protected abstract RenderSection getRenderSection(int x, int y, int z);

    // Sodium builds its trees during extraction, before beginWorld. A pack
    // that integrates its own fog needs the same extent as unfogged terrain.
    @ModifyExpressionValue(method = "getSearchDistance", at = @At(value = "FIELD",
            target = "Lnet/caffeinemc/mods/sodium/client/gui/SodiumOptions$PerformanceSettings;useFogOcclusion:Z"))
    private boolean voxel$terrainFog(boolean enabled) {
        return enabled && KavoraShaders.SHADERS.terrainVisibility()==HostSpec.Terrain.VANILLA;
    }

    // A culled section need not get a rebuild at all. Only pair a voxel
    // edit with a pending mesh when its previous geometry can still draw.
    @Inject(method = "finalizeRenderLists", at = @At("RETURN"))
    private void voxel$visibility(Camera camera, Viewport viewport, FogParameters fog, boolean immediate, CallbackInfo ci) {
        var world = SceneCapture.INSTANCE.localWorld();
        if (world == null || !world.awaitingMeshes()) return;
        world.releaseHidden(pos -> {
            var section = getRenderSection(pos.x(), pos.y(), pos.z());
            return section != null && section.isBuilt() && (renderTree == null || renderTree.isSectionVisible(viewport, section));
        });
    }

    @Inject(method = "onSectionRemoved", at = @At("HEAD"))
    private void voxel$remove(int x, int y, int z, CallbackInfo ci) {
        MeshCapture.remove(x, y, z);
    }

    @Inject(method = "destroy", at = @At("HEAD"))
    private void voxel$destroy(CallbackInfo ci) {
        MeshCapture.reset();
    }
}
