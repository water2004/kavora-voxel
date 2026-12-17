package dev.voxel.shader.spi;

import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * Loader services borrowed for one world render. The pack chooses its own
 * passes, descriptors, history and output transform. Never retain GPU handles
 * across frames. All images are in GENERAL on the game's graphics queue.
 */
public interface ShaderFrame {
    enum Temporal { OFF, PACK, LOADER }
    record Size(int width, int height) {}

    /** Projection offsets in bottom-left render pixels, including the previous frame. */
    record Jitter(float x, float y, float previousX, float previousY) {}

    /** The final jittered projection includes Minecraft's view effects. */
    Matrix4fc projection();
    Size renderSize();
    Size displaySize();
    Jitter jitter();
    Temporal temporal();
    boolean resetHistory();

    /**
     * Top-left VkImageViews at render size. Depth is reversed R32F (sky = 0).
     * Motion is RG16F current-to-previous in unjittered render pixels, positive Y down.
     * HDR is linear RGBA16F and reactive is R8 UNORM. Optional handles are zero.
     * resolved is a sampled RGBA16F view at display size after reconstruct().
     */
    record Inputs(long depth, long motion, long hdr, long reactive, long resolved) {}
    boolean needsInputs();

    /** Call before recording the world. A pack may invalidate more history than the loader. */
    Inputs acquire(VkCommandBuffer cmd, MemoryStack stack, boolean historyValid, float deltaSeconds);

    /** Optional scheduling point between passes. Continue on the returned command buffer. */
    VkCommandBuffer checkpoint(VkCommandBuffer cmd, MemoryStack stack);

    /** Only for LOADER. Replaces the pack's temporal resolve, before exposure and bloom. */
    void reconstruct(VkCommandBuffer cmd, MemoryStack stack);

    /** Publish a display-size RGBA8-compatible VkImage, bottom-left, with no hand or HUD.
     * Use zero when the pack has drawn directly into the full-size game target. */
    void finish(VkCommandBuffer cmd, MemoryStack stack, long displayImage);

    long allocatedBytes();
}
