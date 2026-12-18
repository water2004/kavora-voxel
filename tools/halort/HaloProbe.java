package dev.kavora.shaders.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.*;
import org.lwjgl.vulkan.*;

import static dev.kavora.shaders.vk.VulkanChecks.check;
import static java.nio.file.StandardOpenOption.*;
import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK12.*;

/** Frozen camera experiment only. Never packaged in the mod. */
final class HaloProbe {
    private final VulkanDevice gpu;
    private final Path directory = Path.of(System.getProperty("voxel.haloDir"));
    private final String mode = System.getProperty("voxel.haloMode");
    private final boolean replay = mode.equals("replay") || mode.equals("multi") || mode.equals("fitted");
    private final boolean tracing = mode.equals("pt");
    private final int batches = Integer.getInteger("voxel.haloBatches", 1);
    private final int seed = Integer.getInteger("voxel.haloSeed", 0);
    private final byte[] phase;
    private final long constants;
    private final int width, height, size;
    private final long buffer, allocation, staging, host;
    private final ByteBuffer data;
    private String scene = "";
    private Path pending;
    private int age;

    HaloProbe(VulkanDevice gpu, MemoryStack s, int w, int h) {
        this.gpu = gpu;
        width = (w + 1) / 2;
        height = (h + 1) / 2;
        int stride = switch (mode) {
            case "renderer", "pt" -> 64;
            case "capture" -> 32;
            case "replay", "multi", "fitted" -> 4;
            default -> throw new IllegalArgumentException(mode);
        };
        size = Math.multiplyExact(Math.multiplyExact(width, height), stride);
        try {
            phase = tracing ? Files.readAllBytes(directory.resolve("inverse.f32")) : null;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        var props = VkPhysicalDeviceProperties.calloc(s);
        vkGetPhysicalDeviceProperties(gpu.vkDevice().getPhysicalDevice(), props);
        long align = props.limits().minStorageBufferOffsetAlignment();
        constants = Math.ceilDiv((long)size, align)*align;
        var id = s.mallocLong(1);
        var alloc = s.mallocPointer(1);
        var info = VkBufferCreateInfo.calloc(s).sType$Default().size(tracing ? constants+8+phase.length : size);
        var request = VmaAllocationCreateInfo.calloc(s).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
        var details = VmaAllocationInfo.calloc(s);
        int transfer = VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT;
        info.usage(transfer | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        check(vmaCreateBuffer(gpu.vma(), info, request, id, alloc, details), "HaloRT device");
        buffer = id.get(0);
        allocation = alloc.get(0);
        info.usage(transfer).size(size);
        request.usage(VMA_MEMORY_USAGE_AUTO_PREFER_HOST).flags(
                VMA_ALLOCATION_CREATE_MAPPED_BIT | VMA_ALLOCATION_CREATE_HOST_ACCESS_RANDOM_BIT);
        try {
            check(vmaCreateBuffer(gpu.vma(), info, request, id, alloc, details), "HaloRT staging");
        } catch (RuntimeException | Error e) {
            vmaDestroyBuffer(gpu.vma(), buffer, allocation);
            throw e;
        }
        staging = id.get(0);
        host = alloc.get(0);
        data = MemoryUtil.memByteBuffer(details.pMappedData(), size);
    }

    void bind(VkWriteDescriptorSet set, MemoryStack s) {
        set.descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .pBufferInfo(VkDescriptorBufferInfo.calloc(1,s).buffer(buffer).range(size));
    }

    void bindPhase(VkWriteDescriptorSet set, MemoryStack s) {
        set.descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(
                VkDescriptorBufferInfo.calloc(1,s).buffer(buffer).offset(constants).range(8+phase.length));
    }

    boolean active() { return !scene.equals("warmup") && age <= batches; }
    boolean first() { return active() && age == 1; }

    private void idle() {
        check(vkDeviceWaitIdle(gpu.vkDevice()), "HaloRT frozen frame");
    }

    void begin(VkCommandBuffer cmd, MemoryStack s) {
        try {
            if (pending != null) {
                idle();
                vmaInvalidateAllocation(gpu.vma(), host, 0, size);
                Path part = pending.resolveSibling(pending.getFileName() + ".part");
                try (var file = FileChannel.open(part, CREATE, WRITE, TRUNCATE_EXISTING)) {
                    data.clear();
                    while (data.hasRemaining()) file.write(data);
                }
                Files.move(part, pending, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                pending = null;
            }
            String next = System.getProperty("voxel.scene", "warmup");
            if (!scene.equals(next)) {
                scene = next;
                age = 0;
                if (replay) {
                    if (scene.equals("warmup")) {
                        vkCmdFillBuffer(cmd, buffer, 0, size, 0);
                    } else {
                        Path input = path(".f32");
                        if (Files.size(input) != size) throw new IOException("Incorrect dimensions " + input);
                        idle();
                        try (var file = FileChannel.open(input, READ)) {
                            data.clear();
                            while (data.hasRemaining()) {
                                if (file.read(data) < 0) throw new IOException("Truncated " + input);
                            }
                        }
                        vmaFlushAllocation(gpu.vma(), host, 0, size);
                        vkCmdCopyBuffer(cmd, staging, buffer, VkBufferCopy.calloc(1, s).size(size));
                    }
                }
            }
            age++;
            if (tracing && active()) {
                vkCmdUpdateBuffer(cmd, buffer, constants, s.ints(age-1, seed ^ scene.hashCode()));
                if (first()) {
                    ByteBuffer lut = MemoryUtil.memAlloc(phase.length);
                    try {
                        vkCmdUpdateBuffer(cmd, buffer, constants+8, lut.put(phase).flip());
                    } finally {
                        MemoryUtil.memFree(lut);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Path path(String suffix) {
        return directory.resolve(scene + "." + width + "x" + height + suffix);
    }

    void capture(VkCommandBuffer cmd, MemoryStack s) {
        if (replay || scene.equals("warmup") || age != (tracing ? batches : 4)) return;
        var edge = VkMemoryBarrier.calloc(1, s).sType$Default()
                .srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                0, edge, null, null);
        vkCmdCopyBuffer(cmd, buffer, staging, VkBufferCopy.calloc(1, s).size(size));
        edge.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_HOST_READ_BIT);
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT,
                0, edge, null, null);
        pending = path(tracing ? ".ptdata" : mode.equals("renderer") ? ".pairs" : ".features");
    }

    void release(VulkanCommandEncoder encoder) {
        encoder.queueForDestroy(() -> {
            vmaDestroyBuffer(gpu.vma(), staging, host);
            vmaDestroyBuffer(gpu.vma(), buffer, allocation);
        });
    }
}
