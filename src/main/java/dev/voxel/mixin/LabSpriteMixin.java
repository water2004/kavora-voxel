package dev.voxel.mixin;

import com.mojang.blaze3d.platform.NativeImage;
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
    @Unique private LabMipmaps.Relief voxel$grid;
    @Unique private int voxel$index;

    @Override public void voxel$material(LabMipmaps map) { voxel$map = map; }
    @Override public void voxel$materialIndex(int id) { voxel$index=id; }
    @Override public int voxel$materialIndex() { return voxel$index; }

    @Override public LabMipmaps.Relief voxel$relief() {
        if (voxel$grid==null) {
            var sprite=(SpriteContents)(Object)this;
            voxel$grid=LabMipmaps.Relief.measure(byMipLevel[0],sprite.width(),sprite.height());
        }
        return voxel$grid;
    }

    @Inject(method="increaseMipLevel", at=@At("HEAD"), cancellable=true)
    private void voxel$reduceData(int level, CallbackInfo ci) {
        if (voxel$map == null) return;
        if (voxel$map == LabMipmaps.NORMAL) voxel$relief();
        byMipLevel = voxel$map.extend(byMipLevel,level);
        ci.cancel();
    }
}
