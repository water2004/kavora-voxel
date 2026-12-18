package dev.kavora.shaders.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.pipeline.ShaderSource;
import com.mojang.renderpearl.backend.api.SpvModule;
import com.mojang.renderpearl.frontend.shaders.PipelineBuilder;
import dev.kavora.shaders.terrain.SceneShaders;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import static org.lwjgl.util.spvc.Spv.SpvDim2D;
import static org.lwjgl.util.spvc.Spv.SpvDim3D;

/** The frontend maps dimensions to descriptor classes, but has no 3D case.
 * Check the actual image rank first, then use the combined-sampler class.
 * This does not change the SPIR-V, the native view or any game sampler. */
@Mixin(PipelineBuilder.class)
abstract class SceneSamplerMixin {
    @ModifyExpressionValue(method="generateBackendCreateInfo",at=@At(value="INVOKE",target=
            "Lcom/mojang/renderpearl/backend/api/SpvModule$Reflection$Type;dimensions()I"))
    private int voxel$dimension(int dimension,@Local(argsOnly=true) ShaderSource source,
                                @Local SpvModule.Reflection.Descriptor descriptor) {
        if (!(source instanceof SceneShaders.PackSource pack)) return dimension;
        var sampler=pack.sampler(descriptor.name());
        if (sampler==null) return dimension;
        int expected=pack.volume(sampler.binding())?SpvDim3D:SpvDim2D;
        if (dimension!=expected) throw new IllegalArgumentException("Wrong image dimension for "+descriptor.name());
        return SpvDim2D;
    }
}
