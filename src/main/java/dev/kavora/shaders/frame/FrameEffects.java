package dev.kavora.shaders.frame;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import dev.kavora.sdk.AddonSupport;
import dev.kavora.sdk.NativeEffect;
import dev.kavora.shaders.shader.spi.PackAdapter.Exports;
import dev.kavora.shaders.vk.DeviceProfile;
import dev.kavora.shaders.vk.InterpolationResolve;
import dev.kavora.shaders.settings.VideoSettings;
import java.io.IOException;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static dev.kavora.shaders.settings.VideoOption.*;
import static dev.kavora.shaders.vk.VulkanChecks.check;
import static org.lwjgl.vulkan.VK12.*;

/** Prepared on a worker with its own command pools. Only the render thread
 * hands the finished buffers to RenderPearl. No worker submits to the queue. */
record FrameEffects(Plan plan, NativeEffect retained, Entry sr, Entry fg) {
    private static final Logger LOG = LoggerFactory.getLogger("Kavora/Frames");

    record Plan(int width, int height, int reconstruction, int quality, int interpolation) {
        static Plan current(RenderTarget target, Exports exports) {
            var options = VideoSettings.current();
            int sr = exports.reconstruction() ? options.get(UPSCALER) : 0;
            int fg = exports.interpolation() ? options.get(FRAME_GENERATION) : 0;
            return new Plan(target.width,target.height,sr,sr == 0 ? 0 : options.get(SR_QUALITY),fg);
        }
        boolean enabled() { return reconstruction != 0 || interpolation != 0; }
        boolean sameReconstruction(Plan other) {
            return other != null && width == other.width && height == other.height
                    && reconstruction == other.reconstruction && quality == other.quality;
        }
    }

    record Entry(NativeEffect effect, VkDevice device, long pool, VkCommandBuffer commands, InterpolationResolve resolve) {
        private void releasePool() { vkDestroyCommandPool(device,pool,null); }

        NativeEffect submit(VulkanCommandEncoder encoder) {
            try {
                effect.activate();
            } catch (IOException failure) {
                LOG.warn("Could not activate {}",effect.name,failure);
                discard();
                return null;
            }
            encoder.execute(commands);
            encoder.queueForDestroy(this::releasePool);
            return effect;
        }

        void discard() {
            releasePool();
            if (resolve != null) resolve.close();
            effect.close();
        }
    }

    static FrameEffects prepare(DeviceProfile profile, Plan plan, NativeEffect retained) {
        // A retained SR session belongs to the render thread. Only inspect
        // its immutable input dimensions, even if another edit retires it.
        var sr = retained == null ? create(profile,plan,false,plan.width,plan.height) : null;
        var input = sr == null ? retained : sr.effect;
        var fg = create(profile,plan,true,input == null ? plan.width : input.width,input == null ? plan.height : input.height);
        return new FrameEffects(plan,retained,sr,fg);
    }

    void discard() {
        if (fg != null) fg.discard();
        if (sr != null) sr.discard();
    }

    private static Entry create(DeviceProfile profile, Plan plan, boolean interpolation, int width, int height) {
        int id = interpolation ? plan.interpolation : plan.reconstruction;
        if (id == 0) return null;
        if (!profile.supports(id,interpolation)) {
            LOG.warn("Unavailable provider {} for {} on this device",id,interpolation ? "FG" : "SR");
            return null;
        }
        VkDevice device = profile.backend().vkDevice();
        NativeEffect effect = null;
        long pool = 0;
        try (var stack = MemoryStack.stackPush()) {
            var poolInfo = VkCommandPoolCreateInfo.calloc(stack).sType$Default()
                    .flags(VK_COMMAND_POOL_CREATE_TRANSIENT_BIT)
                    .queueFamilyIndex(profile.backend().graphicsQueue().queueFamilyIndex());
            var handle = stack.mallocLong(1);
            check(vkCreateCommandPool(device,poolInfo,null,handle),"SDK initialization pool");
            pool = handle.get(0);
            var allocation = VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
                    .commandPool(pool).level(VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(1);
            var pointer = stack.mallocPointer(1);
            check(vkAllocateCommandBuffers(device,allocation,pointer),"SDK initialization commands");
            var cmd = new VkCommandBuffer(pointer.get(0),device);
            var begin = VkCommandBufferBeginInfo.calloc(stack).sType$Default().flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
            check(vkBeginCommandBuffer(cmd,begin),"begin SDK initialization");
            effect = new NativeEffect(device,cmd.address(),id,interpolation,plan.quality,plan.width,plan.height,width,height);
            VulkanCommandEncoder.memoryBarrier(cmd,stack);
            check(vkEndCommandBuffer(cmd),"end SDK initialization");
            LOG.info("Prepared {} at {}x{} -> {}x{}",effect.name,effect.width,effect.height,plan.width,plan.height);
            var resolve = interpolation && AddonSupport.packedOutput(id) ? new InterpolationResolve(device) : null;
            return new Entry(effect,device,pool,cmd,resolve);
        } catch (IOException | RuntimeException unavailable) {
            if (pool != 0) vkDestroyCommandPool(device,pool,null);
            if (effect != null) effect.close();
            LOG.warn("Could not prepare optional effect",unavailable);
            return null;
        }
    }
}
