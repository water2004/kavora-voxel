package dev.voxel.vk;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.*;
import dev.voxel.addon.NativeEffect;
import dev.voxel.vk.FrameEffects.Plan;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;

import static dev.voxel.vk.ComputeKernels.check;
import static dev.voxel.vk.HybridCompute.image;
import static org.lwjgl.vulkan.VK12.*;

/** Owns the transition from render resolution to presentation resolution.
 * All GPU work uses the game's queue. Retire the SDKs with the images they used. */
public final class FramePipeline implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger("Kavora/Frames");
    static final int BINDINGS = 118;
    private Plan plan, wanted;
    private CompletableFuture<FrameEffects> pending;
    private final DeviceProfile profile;
    private final VulkanDevice device;
    private final VulkanCommandEncoder encoder;
    private final FrameCamera camera = new FrameCamera();
    private final ArrayList<StorageImage> images = new ArrayList<>();
    private RenderTarget main;
    private TextureTarget reduced, middle, deferred;
    private boolean queued, due;
    private StorageImage hdr, depth, motion, mask, resolved, display, clean, overlayBase, generated, composed;
    private NativeEffect sr, fg;
    private GpuFence generationFence;
    private boolean initialized, inWorld, inputsReady, middleReady, consecutive, failed;
    private int width, height;
    long bytes;

    FramePipeline(DeviceProfile profile, VulkanCommandEncoder encoder, FrameEffects prepared) {
        this.profile = profile;
        this.device = profile.backend;
        this.encoder = encoder;
        if (prepared != null) pending = CompletableFuture.completedFuture(prepared);
    }

    private StorageImage allocate(int w, int h, int format) {
        var texture = StorageImage.create(device,w,h,1,format);
        bytes += texture.allocatedBytes();
        images.add(texture);
        return texture;
    }

    public void startFrame() {
        due = queued;
        queued = false;
        inputsReady = middleReady = inWorld = false;
    }

    public boolean begin(RenderTarget target) {
        main = target;
        var next = Plan.current(target);
        boolean changed = !next.equals(plan) || failed;
        if (changed) {
            boolean disableSr = failed && sr == null && next.equals(plan);
            boolean disableFg = failed && fg == null && next.equals(plan);
            release();
            plan = next;
            width = plan.width();
            height = plan.height();
            wanted = new Plan(width,height,disableSr ? 0 : plan.reconstruction(),plan.quality(),
                    disableFg ? 0 : plan.interpolation());
        }
        if (pending != null && pending.isDone()) {
            var prepared = pending.join();
            pending = null;
            if (!prepared.plan().equals(wanted)) {
                prepared.discard();
            } else {
                wanted = null;
                changed = true;
                if (prepared.sr() != null) {
                    sr = prepared.sr().submit(encoder);
                    if (sr != null) {
                        width = sr.width;
                        height = sr.height;
                    }
                    if (width != plan.width() || height != plan.height())
                        reduced = new TextureTarget("Reconstruction world",width,height,GpuFormat.RGBA8_UNORM,GpuFormat.D32_FLOAT);
                }
                if (prepared.fg() != null) {
                    var entry = prepared.fg();
                    if (entry.effect().width == width && entry.effect().height == height)
                        fg = entry.submit(encoder);
                    else entry.discard();
                }
                LOG.info("Active SR {} FG {} at {}x{} -> {}x{}",sr == null ? "off" : sr.name,
                        fg == null ? "off" : fg.name,width,height,plan.width(),plan.height());
            }
        }
        // Live resize and settings changes coalesce into one pending job.
        // Keep rendering at native resolution until a matching job is ready.
        if (pending == null && wanted != null && wanted.enabled()) {
            Plan request = wanted;
            pending = CompletableFuture.supplyAsync(() -> FrameEffects.prepare(profile,request),
                    task -> Thread.ofPlatform().daemon().name("Kavora Voxel SDK preparation").start(task));
        }
        inWorld = true;
        return changed;
    }

    public RenderTarget target(RenderTarget original) {
        return inWorld && reduced != null && original == main ? reduced : original;
    }

    public boolean reconstructing() { return sr != null; }
    boolean active() { return sr != null || fg != null; }
    int outputWidth() { return plan.width(); }
    int outputHeight() { return plan.height(); }

    public Matrix4f jitter(Matrix4f projection, int frame, float tx, float ty) {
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
        return projection.m20(projection.m20()+2*tx/width).m21(projection.m21()+2*ty/height);
    }

    public void camera(ByteBuffer uniforms, CameraRenderState state, Matrix4f projection, float dt, boolean valid) {
        uniforms.putFloat(camera.x).putFloat(camera.y).putFloat(camera.previousX).putFloat(camera.previousY);
        if (active()) camera.capture(state,projection,width,height,dt,valid);
    }

    void bind(VkCommandBuffer cmd, MemoryStack s, VkWriteDescriptorSet.Buffer sets, long linear, StorageImage low) {
        if (active() && !initialized) {
            hdr = allocate(width,height,VK_FORMAT_R16G16B16A16_SFLOAT);
            depth = allocate(width,height,VK_FORMAT_R32_SFLOAT);
            motion = allocate(width,height,VK_FORMAT_R16G16_SFLOAT);
            mask = allocate(width,height,VK_FORMAT_R8_UNORM);
            if (sr != null) {
                resolved = allocate(plan.width(),plan.height(),VK_FORMAT_R16G16B16A16_SFLOAT);
                display = allocate(plan.width(),plan.height(),VK_FORMAT_R32_UINT);
            }
            if (fg != null) {
                // FFX writes float3. Its Vulkan storage image needs three channels.
                int format = plan.interpolation() == 2 ? VK_FORMAT_B10G11R11_UFLOAT_PACK32 : VK_FORMAT_R8G8B8A8_UNORM;
                clean = allocate(plan.width(),plan.height(),format);
                overlayBase = plan.interpolation() == 2 ? allocate(plan.width(),plan.height(),VK_FORMAT_R8G8B8A8_UNORM) : clean;
                generated = allocate(plan.width(),plan.height(),format);
                composed = allocate(plan.width(),plan.height(),VK_FORMAT_R8G8B8A8_UNORM);
                deferred = new TextureTarget("Real frame",plan.width(),plan.height(),GpuFormat.RGBA8_UNORM,null);
                middle = new TextureTarget("Interpolated frame",plan.width(),plan.height(),GpuFormat.RGBA8_UNORM,null);
            }
            for (var img : images) img.initialize(cmd,s,false);
            initialized = true;
        }
        if (active()) {
            image(s,sets.get(109),hdr.view(),0);
            image(s,sets.get(110),depth.view(),0);
            image(s,sets.get(111),motion.view(),0);
            image(s,sets.get(112),mask.view(),0);
        }
        if (sr != null) image(s,sets.get(35),resolved.view(),linear);
        image(s,sets.get(113),display != null ? display.view() : low.view(),0);
    }

    private static void resource(ByteBuffer b, StorageImage image) {
        b.putLong(image.image()).putLong(image.view());
    }

    private boolean record(NativeEffect effect, VkCommandBuffer cmd, MemoryStack s, StorageImage source,
                           StorageImage output, boolean reset) {
        VulkanCommandEncoder.memoryBarrier(cmd,s);
        ByteBuffer packet = effect.begin(cmd.address(),reset);
        camera.write(packet);
        resource(packet,source);
        resource(packet,depth);
        resource(packet,motion);
        resource(packet,mask);
        resource(packet,output);
        try {
            effect.dispatch();
            return true;
        } catch (IOException error) {
            LOG.warn("Disabling {} until the settings or window size change",effect.name,error);
            failed = true;
            encoder.queueForDestroy(effect::close);
            return false;
        } finally {
            VulkanCommandEncoder.memoryBarrier(cmd,s);
        }
    }

    void reconstruct(VkCommandBuffer cmd, MemoryStack s) {
        if (!record(sr,cmd,s,hdr,resolved,camera.reset)) {
            sr = null;
            blit(cmd,s,hdr.image(),resolved.image(),width,height,false);
            VulkanCommandEncoder.memoryBarrier(cmd,s);
        }
    }

    private void blit(VkCommandBuffer cmd, MemoryStack s, long src, long dst, int w, int h, boolean z) {
        var copy = VkImageBlit.calloc(1,s);
        int aspect = z ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
        copy.srcSubresource().aspectMask(aspect).layerCount(1);
        copy.dstSubresource().aspectMask(aspect).layerCount(1);
        copy.srcOffsets(0).set(0,z ? 0 : h,0);
        copy.srcOffsets(1).set(w,z ? h : 0,1);
        copy.dstOffsets(1).set(plan.width(),plan.height(),1);
        vkCmdBlitImage(cmd,src,VK_IMAGE_LAYOUT_GENERAL,dst,VK_IMAGE_LAYOUT_GENERAL,copy,
                z || w == plan.width() && h == plan.height() ? VK_FILTER_NEAREST : VK_FILTER_LINEAR);
    }

    private void copy(VkCommandBuffer cmd, MemoryStack s, StorageImage image, RenderTarget destination) {
        var copy = VkImageCopy.calloc(1,s);
        copy.extent().set(plan.width(),plan.height(),1);
        copy.srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
        copy.dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
        long dst = ((VulkanGpuTexture)destination.getColorTexture()).vkImage();
        vkCmdCopyImage(cmd,image.image(),VK_IMAGE_LAYOUT_GENERAL,dst,VK_IMAGE_LAYOUT_GENERAL,copy);
    }

    void output(VkCommandBuffer cmd, MemoryStack s, StorageImage low) {
        copy(cmd,s,display != null ? display : low,main);
        if (reduced != null) {
            long from = ((VulkanGpuTexture)reduced.getDepthTexture()).vkImage();
            long to = ((VulkanGpuTexture)main.getDepthTexture()).vkImage();
            blit(cmd,s,from,to,width,height,true);
        }
        inputsReady = !failed && fg != null;
        inWorld = false;
    }

    // In steady state the sequence is middle(n-1,n), real(n),
    // middle(n,n+1). The next world's lighting runs between the two
    // presents without a CPU sleep or an extra game tick.
    VkCommandBuffer presentPrevious(VkCommandBuffer cmd, MemoryStack s) {
        if (!due || camera.reset || fg == null) return cmd;
        due = false;
        VulkanCommandEncoder.memoryBarrier(cmd,s);
        check(vkEndCommandBuffer(cmd),"early world");
        encoder.execute(cmd);
        ((FramePresenter)Minecraft.getInstance()).voxel$presentReal(encoder,deferred.getColorTextureView());
        var next = encoder.allocateAndBeginTransientCommandBuffer();
        VulkanCommandEncoder.memoryBarrier(next,s);
        return next;
    }

    void generate() {
        var client = Minecraft.getInstance();
        if (!inputsReady || client.isPaused() || client.gui.screen()!=null || client.gui.overlay()!=null) {
            consecutive = false;
            return;
        }
        inputsReady = false;
        try (var s = MemoryStack.stackPush()) {
            var cmd = encoder.allocateAndBeginTransientCommandBuffer();
            VulkanCommandEncoder.memoryBarrier(cmd,s);
            blit(cmd,s,((VulkanGpuTexture)main.getColorTexture()).vkImage(),clean.image(),plan.width(),plan.height(),false);
            if (overlayBase != clean)
                blit(cmd,s,((VulkanGpuTexture)main.getColorTexture()).vkImage(),overlayBase.image(),plan.width(),plan.height(),false);
            boolean reset = camera.reset || !consecutive;
            // FFX recycles its private image views at the next dispatch.
            // Wait only for the last use of those views. The early world
            // batch can be executing while the next interpolation is recorded.
            if (generationFence != null) {
                if (!generationFence.awaitCompletion(5_000_000_000L))
                    throw new IllegalStateException("Timed out retiring interpolation inputs");
                generationFence.close();
            }
            consecutive = record(fg,cmd,s,clean,generated,reset);
            if (plan.interpolation() == 2) generationFence = encoder.createFence();
            if (!consecutive) fg = null;
            middleReady = consecutive && !reset;
            check(vkEndCommandBuffer(cmd),"generate frame");
            encoder.execute(cmd);
        }
    }

    GpuTextureView compose(ComputeKernels kernels, long sampler, GpuTextureView original) {
        if (!middleReady) return original;
        middleReady = false;
        try (var s = MemoryStack.stackPush()) {
            var cmd = encoder.allocateAndBeginTransientCommandBuffer();
            VulkanCommandEncoder.memoryBarrier(cmd,s);
            var sets = kernels.descriptors(s,BINDINGS);
            image(s,sets.get(114),((VulkanGpuTextureView)original).vkImageView(),sampler);
            image(s,sets.get(115),overlayBase.view(),sampler);
            image(s,sets.get(116),generated.view(),sampler);
            image(s,sets.get(117),composed.view(),0);
            kernels.run(cmd,Pass.UI_COMPOSE,sets,plan.width(),plan.height());
            VulkanCommandEncoder.memoryBarrier(cmd,s);
            copy(cmd,s,composed,middle);
            VulkanCommandEncoder.memoryBarrier(cmd,s);
            check(vkEndCommandBuffer(cmd),"compose generated frame");
            encoder.execute(cmd);
            deferred.copyColorFrom(main);
            queued = true;
            return middle.getColorTextureView();
        }
    }

    @Override public void close() {
        if (pending != null) {
            pending.join().discard();
            pending = null;
        }
        release();
    }

    private void release() {
        if (generationFence != null) {
            generationFence.close();
            generationFence = null;
        }
        if (sr != null) encoder.queueForDestroy(sr::close);
        if (fg != null) encoder.queueForDestroy(fg::close);
        if (reduced != null) reduced.destroyBuffers();
        if (middle != null) middle.destroyBuffers();
        if (deferred != null) deferred.destroyBuffers();
        due = queued = false;
        for (var texture : images) encoder.queueForDestroy(() -> texture.destroy(device));
        images.clear();
        sr = fg = null;
        reduced = middle = deferred = null;
        display = null;
        initialized = consecutive = failed = inWorld = inputsReady = middleReady = false;
        plan = null;
        bytes = 0;
    }
}
