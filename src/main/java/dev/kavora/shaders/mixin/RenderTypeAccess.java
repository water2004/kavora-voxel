package dev.kavora.shaders.mixin;

import java.util.Map;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(RenderType.class)
public interface RenderTypeAccess {
    @Accessor("state") RenderSetup voxel$setup();

    @Mixin(RenderSetup.class)
    interface Setup {
        @Accessor("textures") Map<String,?> voxel$bindings();
    }

    @Mixin(targets="net.minecraft.client.renderer.rendertype.RenderSetup$TextureBinding")
    interface Binding {
        @Accessor("location") Identifier voxel$location();
    }
}
