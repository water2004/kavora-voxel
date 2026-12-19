package dev.voxel.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import dev.voxel.terrain.LabMaterial;
import dev.voxel.terrain.LabMipmaps;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SpriteContents.class)
abstract class LabSpriteMixin implements LabMipmaps.Tag {
    @Shadow private NativeImage[] byMipLevel;
    @Unique private LabMipmaps voxel$map;
    @Unique private LabMaterial voxel$surface;

    @Override public void voxel$role(LabMipmaps map) { voxel$map = map; }
    @Override public void voxel$material(LabMaterial surface) { voxel$surface=surface; }
    @Override public LabMaterial voxel$material() { return voxel$surface; }

    @Inject(method="increaseMipLevel", at=@At("HEAD"), cancellable=true)
    private void voxel$reduceData(int level, CallbackInfo ci) {
        if (voxel$map == null) return;
        byMipLevel = voxel$map.extend(byMipLevel,level);
        ci.cancel();
    }
}
