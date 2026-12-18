package dev.kavora.shaders.shader.spi;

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

    /** Pass boundary and optional preferred split. Continue on the returned command buffer. */
    VkCommandBuffer checkpoint(VkCommandBuffer cmd, MemoryStack stack, int pass, int total, boolean preferred);

    /** Only for LOADER. Replaces the pack's temporal resolve, before exposure and bloom. */
    void reconstruct(VkCommandBuffer cmd, MemoryStack stack);

    /** Publish display-size RGBA8 images, bottom-left. Zero displayImage means
     * direct rendering. Optional premultiplied foreground is applied after
     * interpolation at all presentation times, before screen effects and HUD. */
    void finish(VkCommandBuffer cmd, MemoryStack stack, long displayImage, long foregroundImage);

    long allocatedBytes();
}
