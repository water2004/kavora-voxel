package dev.voxel.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import static org.lwjgl.vulkan.VK12.*;

/** Only resident while a TLAS is usable. The current visibility image is
 * reusable after the spatial pass consumes its raw samples. */
final class RayHistory implements AutoCloseable {
    private static final int CURRENT = 102, PREVIOUS = 104, SPATIAL = 106;
    static final int NOISE = 107, LAST_BINDING = NOISE;
    private final VulkanDevice device;
    private final VulkanCommandEncoder encoder;
    private record Frame(StorageImage visibility, StorageImage guide) {}
    private Frame current, previous;
    private StorageImage spatial;
    private int width, height;
    private long bytes;

    RayHistory(VulkanDevice device, VulkanCommandEncoder encoder) {
        this.device = device;
        this.encoder = encoder;
    }

    long bytes() { return bytes; }

    private StorageImage allocate(VkCommandBuffer cmd, MemoryStack stack, boolean clear) {
        var image = StorageImage.create(device, width, height, 1, VK_FORMAT_R16G16B16A16_SFLOAT);
        bytes += image.allocatedBytes();
        image.initialize(cmd, stack, clear);
        return image;
    }

    void bind(VkCommandBuffer cmd, MemoryStack stack, VkWriteDescriptorSet.Buffer sets, int w, int h) {
        if (width != w || height != h) {
            close();
            width = w;
            height = h;
            // Hold each image as it is created so partial allocation failures
            // retire with this submission before switching to paged shadows.
            spatial = allocate(cmd, stack, false);
            current = allocateFrame(cmd, stack, false);
            previous = allocateFrame(cmd, stack, true);
            // A zero range in the preceding guide rejects all history,
            // including the first frame after a fallback or resolution change.
            var barrier = VkMemoryBarrier.calloc(1,stack).sType$Default()
                    .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                    0, barrier, null, null);
        } else {
            var old = previous;
            previous = current;
            current = old;
        }
        bindFrame(stack, sets, CURRENT, current);
        bindFrame(stack, sets, PREVIOUS, previous);
        HybridCompute.image(stack, sets.get(SPATIAL), spatial.view(), VK_NULL_HANDLE);
    }

    private Frame allocateFrame(VkCommandBuffer cmd, MemoryStack stack, boolean clearGuide) {
        var visibility = allocate(cmd, stack, false);
        try {
            return new Frame(visibility, allocate(cmd, stack, clearGuide));
        } catch (RuntimeException e) {
            retire(visibility);
            throw e;
        }
    }

    private static void bindFrame(MemoryStack stack, VkWriteDescriptorSet.Buffer sets, int index, Frame frame) {
        HybridCompute.image(stack, sets.get(index), frame.visibility.view(), VK_NULL_HANDLE);
        HybridCompute.image(stack, sets.get(index + 1), frame.guide.view(), VK_NULL_HANDLE);
    }

    private void retire(StorageImage image) {
        encoder.queueForDestroy(() -> image.destroy(device));
    }

    private void retire(Frame frame) {
        if (frame == null) return;
        retire(frame.visibility);
        retire(frame.guide);
    }

    @Override public void close() {
        retire(current);
        retire(previous);
        if (spatial != null) retire(spatial);
        current = previous = null;
        spatial = null;
        width = height = 0;
        bytes = 0;
    }
}
