package dev.voxel.frame;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.*;
import dev.kavora.sdk.NativeEffect;
import dev.voxel.frame.FrameEffects.Plan;
import dev.voxel.settings.VideoOption;
import dev.voxel.settings.VideoSettings;
import dev.voxel.vk.DeviceProfile;
import dev.voxel.vk.InterpolationResolve;
import dev.voxel.vk.StorageImage;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;

import static com.mojang.renderpearl.backend.vulkan.checkpoints.CheckpointExtension.CheckpointType.*;
import static dev.voxel.vk.VulkanChecks.check;
import static org.lwjgl.vulkan.VK12.*;

/** Owns the transition from render resolution to presentation resolution.
 * All GPU work uses the game's queue. Retire the SDKs with the images they used. */
final class FramePipeline implements AutoCloseable, PresentationFrame {
    private static final Logger LOG = LoggerFactory.getLogger("Kavora/Frames");
    private final java.util.List<WorldRenderer.Sample> samples;
    private final FramePresenter presenter;
    private CameraRenderState state;
    private Matrix4f projection;
    private Jitter jitter;
    private Temporal temporal;
    private Size renderSize, displaySize;
    private boolean resetHistory, rendered, previousRendered, acquired, reconstructed;
    private int frame;
    private Inputs views;
    // Only plan describes resources currently bound to the frame. A failed
    // request stays settled until the user changes settings or resizes.
    private Plan plan, settled, requested;
    private int requestFrame;
    private final ExecutorService sessions = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("Kavora Voxel SDK sessions").factory());
    private CompletableFuture<FrameEffects> pending;
    private final DeviceProfile profile;
    private final VulkanDevice device;
    private final VulkanCommandEncoder encoder;
    private final FrameCamera camera = new FrameCamera();
    private final Foreground foreground = new Foreground();
    private final ArrayList<StorageImage> images = new ArrayList<>();
    private RenderTarget main;
    private TextureTarget reduced, foregroundLayer;
    private PresentationBatch batch;
    private InterpolationResolve unpack;
    private StorageImage previousScene;
    private boolean layerReady;
    private StorageImage hdr, depth, motion, mask, resolved, clean, generated;
    private NativeEffect sr, fg;
    private GpuFence generationFence;
    private boolean initialized, inWorld, inputsReady, middleReady, consecutive, failed;
    private int width, height;
    private long bytes;

    FramePipeline(DeviceProfile profile, WorldRenderer world, FramePresenter presenter) {
        this.profile = profile;
        samples = world.jitter();
        this.presenter = presenter;
        device = profile.backend();
        encoder = device.createCommandEncoder();
    }

    void prewarm(RenderTarget target) {
        if (pending == null && plan == null) schedule(Plan.current(target,profile));
    }

    boolean preparing() { return pending != null && !pending.isDone(); }

    private void schedule(Plan request) {
        if (!request.enabled()) return;
        var retained = request.sameReconstruction(plan) ? sr : null;
        pending = CompletableFuture.supplyAsync(() -> FrameEffects.prepare(profile,request,retained),sessions);
    }

    private StorageImage allocate(int w, int h, int format) {
        var texture = StorageImage.create(device,w,h,1,format);
        bytes += texture.allocatedBytes();
        images.add(texture);
        return texture;
    }

    boolean interpolating() { return fg != null; }

    private void cancelPreparation() {
        if (pending == null) return;
        var stale = pending;
        pending = null;
        // Enqueued behind prepare on the same worker, also drained at close.
        sessions.execute(() -> stale.join().discard());
    }

    void startFrame(boolean enabled, boolean hasLevel) {
        if (!enabled || (!hasLevel && plan != null)) {
            if (plan != null) release();
            cancelPreparation();
            requested = null;
        }
        foreground.reset();
        if (batch != null) batch.startFrame();
        previousRendered = rendered;
        rendered = inputsReady = middleReady = inWorld = layerReady = false;
    }

    private void nativeSize(Plan next) {
        release();
        plan = next.nativeSize();
        width = plan.width();
        height = plan.height();
    }

    private void install(FrameEffects prepared, boolean matchingGeneration) {
        var request = prepared.plan();
        if (!request.sameReconstruction(plan)) {
            nativeSize(request);
            if (prepared.sr() != null) sr = prepared.sr().submit(encoder);
            if (sr != null) {
                width = sr.width;
                height = sr.height;
                plan = request.withoutGeneration();
                if (width != plan.width() || height != plan.height())
                    reduced = new TextureTarget("Reconstruction world",width,height,GpuFormat.RGBA8_UNORM,GpuFormat.D32_FLOAT);
            }
        } else releaseGeneration();
        var entry = prepared.fg();
        if (entry != null) {
            if (matchingGeneration && entry.effect().width == width && entry.effect().height == height) {
                fg = entry.submit(encoder);
                if (fg != null) {
                    unpack = entry.resolve();
                    plan = new Plan(plan.width(),plan.height(),plan.reconstruction(),plan.quality(),request.interpolation());
                }
            } else sessions.execute(entry::discard);
        }
        if (matchingGeneration) settled = request;
        LOG.info("Active SR {} FG {} at {}x{} -> {}x{}",sr == null ? "off" : sr.name,
                fg == null ? "off" : fg.name,width,height,plan.width(),plan.height());
    }

    // Switch at a frame boundary. Keep the old render extent until its
    // replacement is ready, including during consecutive edits in the menu.
    private boolean transition(Plan next) {
        var before = plan;
        if (plan == null || plan.width() != next.width() || plan.height() != next.height()) {
            nativeSize(next);
        } else if (failed) {
            if (sr == null) nativeSize(next);
            else releaseGeneration();
            settled = before;
            failed = false;
        }
        if (!next.equals(requested)) {
            requested = next;
            requestFrame = frame;
        }
        if (!next.enabled() && (plan.enabled() || initialized)) nativeSize(next);
        else if (next.interpolation() == 0 && fg != null) {
            if (sr == null) nativeSize(next);
            else releaseGeneration();
        }
        if (pending != null && pending.isDone()) {
            var ready = pending.join();
            pending = null;
            boolean reuse = next.sameReconstruction(plan);
            boolean match = next.equals(ready.plan());
            if (next.sameReconstruction(ready.plan()) && ready.retained() == (reuse ? sr : null)
                    && !next.equals(plan) && (match || !reuse && ready.sr() != null))
                install(ready,match);
            else sessions.execute(ready::discard);
        }
        if (next.equals(plan)) settled = next;
        // Coalesce edits over one in-flight window before starting costly
        // native initialization. Prewarming and disabling never wait on it.
        if (pending == null && !next.equals(settled)
                && frame - requestFrame >= VulkanCommandEncoder.MAX_SUBMITS_IN_FLIGHT) schedule(next);
        return !plan.sameReconstruction(before);
    }

    void begin(RenderTarget target, CameraRenderState state, Matrix4f matrix) {
        main = target;
        boolean changed = transition(Plan.current(target,profile));
        inWorld = true;
        this.state = state;
        projection = matrix;
        var mode = sr != null ? Temporal.SDK :
                !samples.isEmpty() && VideoSettings.current().on(VideoOption.TAA) ? Temporal.TAA : Temporal.OFF;
        resetHistory = changed || !previousRendered || mode != temporal;
        acquired = reconstructed = false;
        temporal = mode;
        renderSize = new Size(width,height);
        displaySize = new Size(plan.width(),plan.height());
        jitterProjection();
    }

    void skipWorld() {
        rendered = consecutive = false;
    }

    RenderTarget target(RenderTarget original) {
        return inWorld && reduced != null && original == main ? reduced : original;
    }

    RenderTarget persistentTarget(RenderTarget current) {
        return reduced != null && current == reduced ? main : current;
    }

    @Override public Matrix4fc projection() { return projection; }
    @Override public Size renderSize() { return renderSize; }
    @Override public Size displaySize() { return displaySize; }
    @Override public Jitter jitter() { return jitter; }
    @Override public Temporal temporal() { return temporal; }
    @Override public boolean resetHistory() { return resetHistory; }
    @Override public boolean needsInputs() { return sr != null || fg != null; }
    @Override public long allocatedBytes() { return bytes; }

    private void jitterProjection() {
        float tx = 0, ty = 0;
        if (temporal == Temporal.TAA) {
            var sample = samples.get(Math.floorMod(frame,samples.size()));
            tx = sample.x();
            ty = sample.y();
        }
        camera.previousX = camera.x;
        camera.previousY = camera.y;
        if (sr != null) {
            float ratio = (float)plan.width()/width;
            int index = 1+Math.floorMod(frame, Math.round(8*ratio*ratio));
            tx = FrameCamera.halton(index,2);
            ty = FrameCamera.halton(index,3);
        }
        camera.x = tx;
        camera.y = ty;
        jitter = new Jitter(tx,ty,camera.previousX,camera.previousY);
        projection.m20(projection.m20()+2*tx/width).m21(projection.m21()+2*ty/height);
        frame++;
    }

    @Override public Inputs acquire(VkCommandBuffer cmd, MemoryStack s, boolean historyValid, float deltaSeconds) {
        if (!inWorld || acquired) throw new IllegalStateException("Expected a new world render");
        acquired = true;
        if (!needsInputs()) return null;
        camera.capture(state,projection,width,height,deltaSeconds,historyValid && !resetHistory);
        int firstNew = images.size();
        if (!initialized) {
            depth = allocate(width,height,VK_FORMAT_R32_SFLOAT);
            motion = allocate(width,height,VK_FORMAT_R16G16_SFLOAT);
            hdr = allocate(width,height,VK_FORMAT_R16G16B16A16_SFLOAT);
            mask = allocate(width,height,VK_FORMAT_R8_UNORM);
            if (sr != null) {
                resolved = allocate(plan.width(),plan.height(),VK_FORMAT_R16G16B16A16_SFLOAT);
            }
            views = new Inputs(depth.view(),motion.view(),view(hdr),view(mask),view(resolved));
            initialized = true;
        }
        if (fg != null && clean == null) {
            int format = unpack != null ? VK_FORMAT_B10G11R11_UFLOAT_PACK32 : VK_FORMAT_R8G8B8A8_UNORM;
            clean = allocate(plan.width(),plan.height(),VK_FORMAT_R8G8B8A8_UNORM);
            generated = allocate(plan.width(),plan.height(),format);
            if (unpack != null) previousScene = allocate(plan.width(),plan.height(),VK_FORMAT_R8G8B8A8_UNORM);
            batch = new PresentationBatch(presenter,encoder,plan.width(),plan.height());
        }
        for (int i = firstNew; i < images.size(); i++) images.get(i).initialize(cmd,s,false);
        return views;
    }

    private static long view(StorageImage image) { return image == null ? 0 : image.view(); }

    private static void resource(ByteBuffer b, StorageImage image) {
        if (image == null) {
            b.putLong(0).putLong(0);
            return;
        }
        b.putLong(image.image()).putLong(image.view());
    }

    private boolean record(NativeEffect effect, VkCommandBuffer cmd, MemoryStack s, StorageImage source,
                           StorageImage output, boolean reset) {
        VulkanCommandEncoder.memoryBarrier(cmd,s);
        var checkpoints=((FramePresenter.Batch)encoder).voxel$checkpoints();
        checkpoints.recordCheckpoint(cmd,BEGIN_RENDER_PASS,()->effect.name);
        ByteBuffer packet = effect.begin(cmd.address(),reset);
        camera.write(packet);
        resource(packet,source);
        resource(packet,depth);
        resource(packet,motion);
        resource(packet,mask);
        resource(packet,output);
        try {
            int count = effect == fg ? batch.targets().size() : 1;
            for (int index = 1; index <= count; index++) {
                effect.dispatch(count,index);
                if (effect == fg && !reset) {
                    VulkanCommandEncoder.memoryBarrier(cmd,s);
                    var target = batch.targets().get(index-1);
                    if (unpack == null) {
                        blit(cmd,s,output.image(),((VulkanGpuTexture)target.getColorTexture()).vkImage(),
                                plan.width(),plan.height(),Blit.FLIP_COLOR);
                    } else {
                        // FFX emits one midpoint. Its input is dead after
                        // dispatch, so reuse it for unpacking the result.
                        var view = (VulkanGpuTextureView)main.getColorTextureView();
                        unpack.apply(cmd,plan.width(),plan.height(),view.vkImageView(),
                                previousScene.view(),motion.view(),output.view(),source.view());
                        VulkanCommandEncoder.memoryBarrier(cmd,s);
                        copy(cmd,s,source.image(),target);
                    }
                }
                // All indices reuse a single SDK output after copying it.
                if (index != count) VulkanCommandEncoder.memoryBarrier(cmd,s);
            }
            return true;
        } catch (IOException error) {
            LOG.warn("Disabling {} until the settings or window size change",effect.name,error);
            failed = true;
            retire(effect);
            return false;
        } finally {
            VulkanCommandEncoder.memoryBarrier(cmd,s);
            checkpoints.recordCheckpoint(cmd,END_RENDER_PASS,()->effect.name);
        }
    }

    @Override public void reconstruct(VkCommandBuffer cmd, MemoryStack s) {
        if (!acquired || sr == null || reconstructed) throw new IllegalStateException("Unexpected reconstruction");
        reconstructed = true;
        if (!record(sr,cmd,s,hdr,resolved,camera.reset)) {
            sr = null;
            blit(cmd,s,hdr.image(),resolved.image(),width,height,Blit.COLOR);
            VulkanCommandEncoder.memoryBarrier(cmd,s);
        }
    }

    private enum Blit { COLOR, FLIP_COLOR, DEPTH }

    private void blit(VkCommandBuffer cmd, MemoryStack s, long src, long dst, int w, int h, Blit mode) {
        boolean z=mode==Blit.DEPTH, flip=mode==Blit.FLIP_COLOR;
        var copy = VkImageBlit.calloc(1,s);
        int aspect = z ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
        copy.srcSubresource().aspectMask(aspect).layerCount(1);
        copy.dstSubresource().aspectMask(aspect).layerCount(1);
        copy.srcOffsets(0).set(0,flip ? h : 0,0);
        copy.srcOffsets(1).set(w,flip ? 0 : h,1);
        copy.dstOffsets(1).set(plan.width(),plan.height(),1);
        vkCmdBlitImage(cmd,src,VK_IMAGE_LAYOUT_GENERAL,dst,VK_IMAGE_LAYOUT_GENERAL,copy,
                z || w == plan.width() && h == plan.height() ? VK_FILTER_NEAREST : VK_FILTER_LINEAR);
    }

    private void copy(VkCommandBuffer cmd, MemoryStack s, long image, RenderTarget destination) {
        copy(cmd,s,image,((VulkanGpuTexture)destination.getColorTexture()).vkImage());
    }

    private void copy(VkCommandBuffer cmd, MemoryStack s, long image, long dst) {
        var copy = VkImageCopy.calloc(1,s);
        copy.extent().set(plan.width(),plan.height(),1);
        copy.srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
        copy.dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
        vkCmdCopyImage(cmd,image,VK_IMAGE_LAYOUT_GENERAL,dst,VK_IMAGE_LAYOUT_GENERAL,copy);
    }

    @Override public void finish(VkCommandBuffer cmd, MemoryStack s, long displayImage, long foregroundImage) {
        if (!inWorld || (needsInputs() && !acquired) || (temporal == Temporal.SDK && !reconstructed))
            throw new IllegalStateException("Incomplete world render");
        if (displayImage == 0 && reduced != null)
            throw new IllegalArgumentException("A reduced world needs display-size output");
        VulkanCommandEncoder.memoryBarrier(cmd,s);
        if (displayImage != 0) copy(cmd,s,displayImage,main);
        if (foregroundImage!=0) {
            if (foregroundLayer==null) foregroundLayer=new TextureTarget("Pack foreground",plan.width(),plan.height(),GpuFormat.RGBA8_UNORM,null);
            copy(cmd,s,foregroundImage,foregroundLayer);
            layerReady=true;
        }
        if (reduced != null) {
            long from = ((VulkanGpuTexture)reduced.getDepthTexture()).vkImage();
            long to = ((VulkanGpuTexture)main.getDepthTexture()).vkImage();
            blit(cmd,s,from,to,width,height,Blit.DEPTH);
        }
        VulkanCommandEncoder.memoryBarrier(cmd,s);
        rendered = true;
        inputsReady = !failed && fg != null;
        inWorld = false;
    }

    @Override public VkCommandBuffer checkpoint(VkCommandBuffer cmd, MemoryStack s, int pass, int total, boolean preferred) {
        if (batch == null || camera.reset || !batch.due(pass,total,preferred)) return cmd;
        VulkanCommandEncoder.memoryBarrier(cmd,s);
        check(vkEndCommandBuffer(cmd),"early world");
        encoder.execute(cmd);
        batch.presentNext();
        var next = encoder.allocateAndBeginTransientCommandBuffer();
        VulkanCommandEncoder.memoryBarrier(next,s);
        return next;
    }

    void generate(boolean allowed) {
        // A short frame may have no useful mid-frame checkpoint.
        if (inputsReady && !camera.reset) batch.drain();
        if (!inputsReady || !allowed) {
            consecutive = false;
            return;
        }
        inputsReady = false;
        int requestedMultiplier = VideoSettings.current().get(VideoOption.FG_MULTIPLIER);
        int multiplier = plan.interpolation() == requested.interpolation() || batch.targets().isEmpty()
                ? Math.min(requestedMultiplier,profile.maxMultiplier(plan.interpolation()))
                : batch.targets().size()+1;
        if (batch.targets().size() != multiplier-1) {
            batch.resize(multiplier-1);
            consecutive = false;
            LOG.info("{} using {}x ({} intermediate frames, requested {}x)",fg.name,multiplier,multiplier-1,requestedMultiplier);
        }
        try (var s = MemoryStack.stackPush()) {
            var cmd = encoder.allocateAndBeginTransientCommandBuffer();
            VulkanCommandEncoder.memoryBarrier(cmd,s);
            blit(cmd,s,((VulkanGpuTexture)main.getColorTexture()).vkImage(),clean.image(),plan.width(),plan.height(),Blit.FLIP_COLOR);
            boolean reset = camera.reset || !consecutive;
            // FFX recycles its private image views at the next dispatch.
            // Wait only for the last use of those views. The early world
            // batch can be executing while the next interpolation is recorded.
            if (generationFence != null) {
                if (!generationFence.awaitCompletion(5_000_000_000L))
                    throw new IllegalStateException("Timed out retiring interpolation inputs");
                generationFence.close();
                generationFence = null;
            }
            consecutive = record(fg,cmd,s,clean,generated,reset);
            // The deferred present includes view models and HUD. Keep a
            // separate, unconverted endpoint for the next real pair.
            if (consecutive && previousScene != null) {
                copy(cmd,s,((VulkanGpuTexture)main.getColorTexture()).vkImage(),previousScene.image());
                // record() ended before this copy. Finish reading the clean
                // endpoint before the hand and HUD blend into the main target.
                VulkanCommandEncoder.memoryBarrier(cmd,s);
            }
            if (plan.interpolation() == 2) generationFence = encoder.createFence();
            if (!consecutive) fg = null;
            middleReady = consecutive && !reset;
            check(vkEndCommandBuffer(cmd),"generate frame");
            encoder.execute(cmd);
            if (middleReady) {
                var clear = com.mojang.blaze3d.systems.RenderSystem.getDevice().createCommandEncoder();
                for (var target : batch.targets()) clear.clearDepthTexture(target.getDepthTexture(),0.0);
            }
        }
    }

    void publishForeground() {
        if (!layerReady) return;
        layerReady=false;
        var view=foregroundLayer.getColorTextureView();
        Foreground.composite(main,view);
        if (middleReady) for (var target : batch.targets()) Foreground.composite(target,view);
    }

    GpuTextureView foregroundTarget(GpuTextureView original) {
        if (!middleReady || original != main.getColorTextureView()) return original;
        // The previous real frame has already been presented. Its storage is
        // free until compose() saves the completed frame for the next present.
        return foreground.begin(batch.scratch());
    }

    void finishForeground() {
        if (middleReady) foreground.finish(main,batch.targets());
    }

    java.util.List<? extends RenderTarget> overlayTargets(GpuTextureView destination) {
        return middleReady && destination == main.getColorTextureView() ? batch.targets() : java.util.List.of();
    }

    GpuTextureView compose(GpuTextureView original) {
        if (!middleReady) return original;
        middleReady = false;
        return batch.compose(main);
    }

    @Override public void close() {
        cancelPreparation();
        release();
        sessions.close();
    }

    private void retire(NativeEffect effect) {
        // RenderPearl runs this callback only after GPU completion. Device
        // shutdown can drain its final callbacks after the worker has joined.
        encoder.queueForDestroy(() -> {
            if (sessions.isShutdown()) effect.close();
            else sessions.execute(effect::close);
        });
    }

    private void retire(StorageImage image) {
        if (image == null) return;
        images.remove(image);
        bytes -= image.allocatedBytes();
        encoder.queueForDestroy(() -> image.destroy(device));
    }

    private void releaseGeneration() {
        if (generationFence != null) {
            generationFence.close();
            generationFence = null;
        }
        if (fg != null) retire(fg);
        if (unpack != null) encoder.queueForDestroy(unpack::close);
        unpack = null;
        if (batch != null) batch.close();
        retire(previousScene);
        previousScene = null;
        retire(clean);
        retire(generated);
        fg = null;
        if (plan != null) plan = plan.withoutGeneration();
        batch = null;
        clean = generated = null;
        foreground.reset();
        consecutive = inputsReady = middleReady = false;
    }

    private void release() {
        releaseGeneration();
        if (sr != null) retire(sr);
        if (reduced != null) reduced.destroyBuffers();
        if (foregroundLayer != null) foregroundLayer.destroyBuffers();
        for (var texture : images) encoder.queueForDestroy(() -> texture.destroy(device));
        images.clear();
        sr = null;
        reduced = foregroundLayer = null;
        hdr = depth = motion = mask = resolved = null;
        views = null;
        rendered = false;
        initialized = failed = inWorld = false;
        plan = settled = null;
        bytes = 0;
    }
}
