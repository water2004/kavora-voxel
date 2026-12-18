package dev.kavora.shaders.vk;

import java.util.concurrent.CancellationException;
import dev.kavora.shaders.shader.spi.PackAdapter.Compilation;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static dev.kavora.shaders.KavoraShaders.LOG;

/** Device-only construction. Worker tasks never submit or access the game command pool. */
public final class PipelineJob implements AutoCloseable, Compilation {
    record Ready(GraphPipelines kernels, BatchPipelines batch) {
        void destroy() {
            if (batch != null) batch.destroy();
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

    final PackSpec spec;

    public PipelineJob(PackSpec spec,DeviceProfile profile) {
        this.spec=spec;
        this.profile = profile;
        boolean matrices = profile.matrices() && spec.hasBatch();
        int count=0;
        for(Pass pass:spec.steps) if(pass.program!=null && profile.allows(pass.requires,matrices)) count++;
        total = count + (matrices ? spec.program.kernels().length : 0);
        progress = new Progress(0, total, "");
        result = CompletableFuture.supplyAsync(this::build,
                task -> Thread.ofPlatform().daemon().name("Kavora Shaders pipeline compiler").start(task));
    }

    private void advance(String stage) {
        if (stopping) throw new CancellationException();
        int finished = progress.stage().isEmpty() ? 0 : progress.finished() + 1;
        progress = new Progress(finished, total, stage);
    }

    private Ready build() {
        GraphPipelines kernels = null;
        BatchPipelines batch = null;
        try {
            batch = BatchPipelines.prepare(spec,profile,this::advance);
            kernels = new GraphPipelines(spec,profile, null, null, batch != null, this::advance);
            progress = new Progress(total, total, "");
            LOG.info("Prepared {} Vulkan pipelines in {} ms", total, (System.nanoTime()-started)/1_000_000);
            return new Ready(kernels,batch);
        } catch (Throwable error) {
            if (batch != null) batch.destroy();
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
