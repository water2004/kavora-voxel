package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import dev.kavora.shaders.shader.spi.HostSpec.Effect;
import static dev.kavora.shaders.KavoraShaders.SHADERS;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.WaterFluid;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(WaterFluid.class)
abstract class WaterFluidMixin {
    // Suspended particles are part of the scattering volume. Preserve
    // game events, bubbles, item trails and the vanilla rendering path.
    @WrapWithCondition(method = "animateTick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;addParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V"))
    private boolean voxel$sediment(Level level, ParticleOptions particle, double x, double y, double z,
                                    double vx, double vy, double vz) {
        return particle != ParticleTypes.UNDERWATER || !SHADERS.owns(Effect.UNDERWATER,level);
    }
}
