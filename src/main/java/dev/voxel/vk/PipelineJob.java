package dev.voxel.vk;

import java.util.concurrent.CancellationException;
import dev.voxel.shader.spi.PackAdapter.Compilation;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static dev.voxel.KavoraVoxel.LOG;

/** Device-only construction. Worker tasks never submit or access the game command pool. */
public final class PipelineJob implements AutoCloseable, Compilation {
    record Ready(ComputeKernels kernels, SurfaceRaster terrain, SurfaceRaster lab, CloudPipelines clouds) {
        void destroy() {
            if (clouds != null) clouds.destroy();
            if (lab != null) lab.destroy();
            if (terrain != null) terrain.destroy();
            kernels.destroy();
        }
    }

    private final int total;
    private final long started = System.nanoTime();
    private volatile Progress progress;
    private volatile boolean stopping;
    private final CompletableFuture<Ready> result;
    private boolean transferred;

    final DeviceProfile profile;

    public PipelineJob(DeviceProfile profile, boolean terrain) {
        this.profile = profile;
        boolean matrices = profile.clouds();
        int count=0;
        for(Pass pass:Pass.ORDER) if(pass.shouldCompile(matrices, profile.rays(), profile.reconstruction())) count++;
        total = count + (terrain ? 2 : 0) + (matrices ? CloudPipelines.COUNT : 0);
        progress = new Progress(0, total, "");
        result = CompletableFuture.supplyAsync(() -> build(terrain),
                task -> Thread.ofPlatform().daemon().name("Kavora Voxel pipeline compiler").start(task));
    }

    private void advance(String stage) {
        if (stopping) throw new CancellationException();
        int finished = progress.stage().isEmpty() ? 0 : progress.finished() + 1;
        progress = new Progress(finished, total, stage);
    }

    private Ready build(boolean terrain) {
        var device = profile.backend.vkDevice();
        ComputeKernels kernels = null;
        CloudPipelines clouds = null;
        SurfaceRaster plain = null, lab = null;
        try {
            clouds = CloudPipelines.prepare(profile,this::advance);
            kernels = new ComputeKernels(profile, null, null, clouds != null, this::advance);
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
