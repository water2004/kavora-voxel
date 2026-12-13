package dev.voxel.mixin;

import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import java.util.List;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(StagedVertexBuffer.Draw.class)
public interface MotionDrawAccess {
    @Accessor("vertexCount") int voxel$vertexCount();
    @Accessor("vertexOffset") int voxel$vertexOffset();
    @Accessor("format") VertexFormat voxel$format();
    @Accessor("vertexBufferSlices") List<ByteBufferBuilder.Result> voxel$slices();
}
