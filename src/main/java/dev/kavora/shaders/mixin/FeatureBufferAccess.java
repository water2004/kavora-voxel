package dev.kavora.shaders.mixin;

import java.util.List;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(FeatureRenderDispatcher.class)
public interface FeatureBufferAccess {
    @Mixin(StagedVertexBuffer.class)
    interface Staging {
        @Invoker("finishLastVertexBuilder") void voxel$finish();
        @Accessor("draws") List<StagedVertexBuffer.Draw> voxel$draws();
    }

    @Mutable @Accessor("stagedVertexBuffer") void voxel$staging(StagedVertexBuffer buffer);
}
