package dev.kavora.shaders.frame;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import java.util.ArrayList;
import java.util.List;

/** One real pair produces G1, ..., Gn, R. Minecraft presents G1 normally.
 * The remaining n presents are interleaved with the next world's commands
 * before its interpolation can reuse these images. */
final class PresentationBatch implements AutoCloseable {
    private final FramePresenter presenter;
    private final VulkanCommandEncoder encoder;
    private final ArrayList<TextureTarget> generated = new ArrayList<>();
    private final TextureTarget real;
    private boolean queued;
    private int next;

    PresentationBatch(FramePresenter presenter, VulkanCommandEncoder encoder, int width, int height) {
        this.presenter = presenter;
        this.encoder = encoder;
        real = new TextureTarget("Real frame",width,height,GpuFormat.RGBA8_UNORM,null);
    }

    void resize(int count) {
        while (generated.size() > count) generated.removeLast().destroyBuffers();
        while (generated.size() < count) generated.add(new TextureTarget("Interpolated frame " + (generated.size()+1),
                real.width,real.height,GpuFormat.RGBA8_UNORM,GpuFormat.D32_FLOAT));
    }

    List<TextureTarget> targets() { return generated; }
    RenderTarget scratch() { return real; }

    GpuTextureView compose(RenderTarget current) {
        real.copyColorFrom(current);
        queued = true;
        return generated.getFirst().getColorTextureView();
    }

    void startFrame() {
        next = queued ? 1 : 0;
        queued = false;
    }

    boolean due(int pass, int total, boolean preferred) {
        if (next == 0) return false;
        // Retain the pack's preferred midpoint for a single intermediate.
        // For multiple presents distribute cuts over the graph, in order.
        int count = generated.size();
        return count == 1 ? preferred : (long)pass*(count+1) >= (long)next*total;
    }

    void presentNext() {
        boolean last = next == generated.size();
        var target = last ? real : generated.get(next);
        boolean ready = presenter.voxel$presentExtra(encoder,target.getColorTextureView());
        next = ready && !last ? next+1 : 0;
    }

    void drain() {
        while (next != 0) presentNext();
    }

    @Override public void close() {
        resize(0);
        real.destroyBuffers();
    }
}
