package dev.voxel.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SpriteContents.class)
public interface SpriteAccess {
    @Accessor("originalImage")
    NativeImage voxel$originalImage();

    @Accessor("byMipLevel")
    NativeImage[] voxel$mips();
}
