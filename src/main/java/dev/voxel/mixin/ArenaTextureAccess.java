package dev.voxel.mixin;

import net.caffeinemc.mods.sodium.client.gpu.arena.BufferArena;
import net.caffeinemc.mods.sodium.client.gpu.arena.SharedBufferArena;
import net.caffeinemc.mods.sodium.client.gpu.arena.SingleOwnerBufferArena;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=BufferArena.class,remap=false)
public interface ArenaTextureAccess {
    @Accessor("textureId") Identifier voxel$textureId();
}

// Sodium 0.9.2 registers one debug map per arena. Only the deletion
// that closes the backing buffer ends the texture's lifetime. Dropping
// one owner of a shared arena and resizing a live arena do not.
@Mixin(value={SharedBufferArena.class,SingleOwnerBufferArena.class},remap=false)
abstract class ArenaTextureMixin {
    @Inject(method={"deleteShared","deleteSingleOwner"},at=@At(value="INVOKE",
            target="Lcom/mojang/renderpearl/api/buffers/GpuBuffer;close()V"))
    private void voxel$releaseMap(CallbackInfo ci) {
        var manager=Minecraft.getInstance().getTextureManager();
        var id=((ArenaTextureAccess)this).voxel$textureId();
        if (((TextureRegistryAccess)manager).voxel$textures().get(id)==((BufferArena)(Object)this).texture)
            manager.release(id);
    }
}
