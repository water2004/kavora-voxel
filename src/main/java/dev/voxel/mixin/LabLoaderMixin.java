package dev.voxel.mixin;

import dev.voxel.terrain.LabMipmaps;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.Executor;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SpriteLoader.class)
abstract class LabLoaderMixin {
    // Identify pairs before the asynchronous mip tasks. Never classify
    // an unrelated sprite by suffix alone.
    @Inject(method="stitch",at=@At("HEAD"))
    private void voxel$identify(List<SpriteContents> sprites, int level, Executor executor,
                                CallbackInfoReturnable<SpriteLoader.Preparations> result) {
        if (!LabMipmaps.ENABLED) return;
        var byName = new HashMap<Identifier, SpriteContents>();
        for (var s : sprites) byName.put(s.name(),s);
        int index=0;
        for (var id : byName.keySet()) {
            var n = byName.get(id.withSuffix("_n"));
            var s = byName.get(id.withSuffix("_s"));
            if (n != null) ((LabMipmaps.Tag)n).voxel$material(LabMipmaps.NORMAL);
            if (s != null) ((LabMipmaps.Tag)s).voxel$material(LabMipmaps.SPECULAR);
            ((LabMipmaps.Tag)byName.get(id)).voxel$materialIndex(n!=null || s!=null ? ++index : 0);
        }
    }
}
