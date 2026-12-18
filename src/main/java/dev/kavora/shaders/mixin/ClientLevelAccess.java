package dev.kavora.shaders.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(ClientLevel.class)
public interface ClientLevelAccess {
    // Use the game's getter so the accessibility option also applies to packs.
    @Invoker("getSkyFlashTime") int voxel$skyFlashTime();
}
