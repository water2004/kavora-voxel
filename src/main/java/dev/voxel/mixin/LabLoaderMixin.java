package dev.voxel.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import dev.voxel.terrain.LabMaterial;
import dev.voxel.terrain.LabMipmaps;
import java.util.List;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(SpriteLoader.class)
abstract class LabLoaderMixin {
    @Shadow @Final private Identifier location;
    @Shadow @Final private int maxSupportedTextureSize;

    @ModifyVariable(method="stitch",at=@At("HEAD"),argsOnly=true,ordinal=0)
    private List<SpriteContents> voxel$materials(List<SpriteContents> sprites, @Local(argsOnly=true) int level) {
        if (!LabMipmaps.ENABLED) return sprites;
        return LabMaterial.prepare(location,sprites,level,maxSupportedTextureSize);
    }
}
