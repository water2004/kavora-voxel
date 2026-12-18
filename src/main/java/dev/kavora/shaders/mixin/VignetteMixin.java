package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.kavora.shaders.shader.spi.HostSpec.Effect;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import static dev.kavora.shaders.KavoraShaders.SHADERS;

@Mixin(Hud.class)
abstract class VignetteMixin {
    // Keep the world border warning, all other overlays and the user's option intact.
    @ModifyExpressionValue(method = "extractVignette", at = @At(value = "FIELD",
            target = "Lnet/minecraft/client/gui/Hud;vignetteBrightness:F"))
    private float voxel$ambientVignette(float brightness) {
        return SHADERS.owns(Effect.VIGNETTE) ? 0.0f : brightness;
    }
}
