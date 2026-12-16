package dev.voxel.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import static dev.voxel.vk.ComputeKernels.check;
import static java.nio.file.StandardOpenOption.*;
import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK12.*;

/** Synchronous, same-frame benchmark. The host copy and queue stall are deliberately timed. */
final class LiveTransfer {
    private final VulkanDevice device;
    private final Process worker;
    private final ByteBuffer shared;
    private final int bytes;
    private final int span = Integer.getInteger("voxel.haloSpan");
    private static final String[] labels = {"current", "full", "local", "half"};
    private static final int[] pattern = {0, 1, 2, 3, 0, 1};
    int mode;

    LiveTransfer(VulkanDevice device, Path folder, int w, int h) {
        this.device = device;
        bytes = w*h*24;
        Path file = folder.resolve("exchange.bin");
        try (var channel = FileChannel.open(file, READ, WRITE, CREATE, TRUNCATE_EXISTING)) {
            shared = channel.map(FileChannel.MapMode.READ_WRITE, 0, bytes);
            worker = new ProcessBuilder(System.getProperty("voxel.haloPython"), System.getProperty("voxel.haloWorker"),
                    "--worker", file.toString(), Integer.toString(w), Integer.toString(h))
                    .redirectError(ProcessBuilder.Redirect.INHERIT).start();
            if (worker.getInputStream().read() != 42) throw new IOException("HaloRT worker startup failed");
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    void select(String scene, int age) {
        mode = scene.equals("warmup") ? 0 : pattern[((age-1)/span)%pattern.length];
        System.setProperty("voxel.haloSample", labels[mode]);
    }

    VkCommandBuffer infer(VulkanCommandEncoder encoder, VkCommandBuffer cmd, MemoryStack s,
                          long buffer, long staging, long host, ByteBuffer data) {
        var edge = VkMemoryBarrier.calloc(1,s).sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
                .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                0, edge, null, null);
        var copy = VkBufferCopy.calloc(1,s).size(bytes);
        vkCmdCopyBuffer(cmd, buffer, staging, copy);
        edge.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_HOST_READ_BIT);
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0, edge, null, null);
        check(vkEndCommandBuffer(cmd), "HaloRT features");
        encoder.execute(cmd);
        encoder.submit();
        check(vkDeviceWaitIdle(device.vkDevice()), "HaloRT readback");
        vmaInvalidateAllocation(device.vma(),host,0,bytes);
        shared.clear().put(data.clear());
        try {
            worker.getOutputStream().write(mode);
            worker.getOutputStream().flush();
            if (worker.getInputStream().read() != mode) throw new IOException("HaloRT worker lost");
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
        int response = bytes/6;
        data.clear().put(shared.clear().limit(response));
        vmaFlushAllocation(device.vma(),host,0,response);
        cmd = encoder.allocateAndBeginTransientCommandBuffer();
        VulkanCommandEncoder.memoryBarrier(cmd,s);
        vkCmdCopyBuffer(cmd, staging, buffer, copy.size(response));
        edge.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                0, edge, null, null);
        return cmd;
    }

    void close() {
        try {
            worker.getOutputStream().close();
        } catch (IOException e) {
            worker.destroy();
        }
    }
}
