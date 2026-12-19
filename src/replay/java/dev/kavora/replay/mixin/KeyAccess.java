package dev.kavora.replay.mixin;

import net.minecraft.client.KeyMapping;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(KeyMapping.class)
public interface KeyAccess {
    @Accessor("clickCount") int replay$clicks();
    @Accessor("clickCount") void replay$setClicks(int count);
}
