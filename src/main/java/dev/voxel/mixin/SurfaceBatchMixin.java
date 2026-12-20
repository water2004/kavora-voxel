package dev.voxel.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.checkpoints.CheckpointExtension.CheckpointStorage;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanTransientMemory;
import com.mojang.renderpearl.backend.vulkan.VulkanQueue;
import dev.voxel.frame.FramePresenter;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(VulkanCommandEncoder.class)
abstract class SurfaceBatchMixin implements FramePresenter.Batch {
    @Shadow @Final private VulkanDevice device;
    @Shadow @Final private VulkanTransientMemory transientMemory;
    @Shadow private VulkanQueue.Submission submissionBuilder;
    @Shadow @Final private CheckpointStorage checkpointStorage;

    @Override public CheckpointStorage voxel$checkpoints() { return checkpointStorage; }

    // VulkanGpuSurface.blitFromTexture ends the current command buffer and
    // appends a WSI signal. Flush just this batch. A full encoder.submit()
    // here would recycle staging, transient commands and descriptors still
    // needed by the second half of the very same game frame.
    @Override public void voxel$flushSurfaceBlit() {
        ((FramePresenter.Uploads)transientMemory).voxel$sealUploads();
        submissionBuilder.close();
        submissionBuilder = device.graphicsQueue().beginSubmit();
        transientMemory.beginSubmit();
    }
}
