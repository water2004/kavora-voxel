package dev.voxel.vk;

import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import dev.voxel.mixin.DeviceAccess;
import org.lwjgl.vulkan.VkDevice;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static dev.voxel.KavoraVoxel.LOG;

/** Device-only pipeline construction. No command pools, uploads, UI or game state on this thread. */
public final class PipelineJob implements AutoCloseable {
    record Ready(ComputeKernels kernels, SurfaceRaster terrain, SurfaceRaster lab, CloudPipelines clouds) {
        void destroy() {
            if (clouds != null) clouds.destroy();
            if (lab != null) lab.destroy();
            if (terrain != null) terrain.destroy();
            kernels.destroy();
        }
    }

    public record Progress(int finished, int total, String stage) {}
    private final int total;
    private final long started = System.nanoTime();
    private volatile Progress progress;
    private volatile boolean stopping;
    private final CompletableFuture<Ready> result;
    private boolean transferred;

    public PipelineJob(GpuDevice gpu, boolean terrain) {
        VkDevice device = ((VulkanDevice)((DeviceAccess)gpu).voxel$backend()).vkDevice();
        boolean matrices=device.getCapabilities().VK_KHR_cooperative_matrix;
        int count=0;
        for(Pass pass:Pass.ORDER) if(pass.compute(matrices) && (pass!=Pass.RAY_LIGHTING || RayFeatures.available())) count++;
        total = count + (terrain ? 2 : 0) + (matrices ? CloudPipelines.COUNT : 0);
        progress = new Progress(0, total, "");
        result = CompletableFuture.supplyAsync(() -> build(device, terrain),
                task -> Thread.ofPlatform().daemon().name("Kavora Voxel pipeline compiler").start(task));
    }

    private void advance(String stage) {
        if (stopping) throw new CancellationException();
        int finished = progress.stage().isEmpty() ? 0 : progress.finished() + 1;
        progress = new Progress(finished, total, stage);
    }

    private Ready build(VkDevice device, boolean terrain) {
        ComputeKernels kernels = null;
        CloudPipelines clouds = null;
        SurfaceRaster plain = null, lab = null;
        try {
            clouds = CloudPipelines.prepare(device,this::advance);
            kernels = new ComputeKernels(device, null, null, clouds != null, this::advance);
            if (terrain) {
                advance("terrain");
                plain = new SurfaceRaster(device, false);
                advance("terrain_labpbr");
                lab = new SurfaceRaster(device, true);
            }
            progress = new Progress(total, total, "");
            LOG.info("Prepared {} Vulkan pipelines in {} ms", total, (System.nanoTime()-started)/1_000_000);
            return new Ready(kernels, plain, lab, clouds);
        } catch (Throwable error) {
            if (clouds != null) clouds.destroy();
            if (lab != null) lab.destroy();
            if (plain != null) plain.destroy();
            if (kernels != null) kernels.destroy();
            if (!stopping) LOG.error("Vulkan pipeline preparation failed at {}", progress.stage(), error);
            throw new CompletionException(error);
        }
    }

    public double elapsedSeconds() { return (System.nanoTime()-started)*1e-9; }
    public Progress progress() { return progress; }
    public boolean done() { return result.isDone(); }
    public boolean failed() { return result.isCompletedExceptionally(); }

    Ready take() {
        Ready ready = result.getNow(null);
        if (transferred || ready == null) throw new IllegalStateException("Pipelines unavailable");
        transferred = true;
        return ready;
    }

    @Override public void close() {
        // Device teardown is the only wait. A cancelled join can reuse the
        // running job. Never destroy a VkDevice under a driver compilation.
        stopping = true;
        if (!transferred) {
            Ready ready = result.exceptionally(error -> null).join();
            if (ready != null) ready.destroy();
        }
    }
}
