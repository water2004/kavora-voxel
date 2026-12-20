package dev.voxel.frame;

import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.checkpoints.CheckpointExtension.CheckpointStorage;

/** The game owns surface recovery and the device owns all submission lifetimes. */
public interface FramePresenter {
    boolean voxel$presentExtra(VulkanCommandEncoder encoder, GpuTextureView frame);

    interface Uploads {
        void voxel$sealUploads();
    }

    interface Batch {
        void voxel$flushSurfaceBlit();
        CheckpointStorage voxel$checkpoints();
    }
}
