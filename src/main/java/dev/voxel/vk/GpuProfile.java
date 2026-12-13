package dev.voxel.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanQueryPool;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.VmaBudget;
import org.lwjgl.vulkan.*;
import org.slf4j.LoggerFactory;

import static org.lwjgl.util.vma.Vma.vmaGetHeapBudgets;
import static org.lwjgl.vulkan.VK12.*;

/** Read timestamps only when RenderPearl retires the submission. No queue waits. */
final class GpuProfile extends VulkanQueryPool {
    private static final int SLOT_COUNT = VulkanCommandEncoder.MAX_SUBMITS_IN_FLIGHT + 1;
    private static final int MARKS = Pass.ORDER.length + 5;
    private final VulkanDevice device;
    private final PrintWriter csv;
    private final StringBuilder line = new StringBuilder(192);
    private final boolean[] inFlight = new boolean[SLOT_COUNT];
    private final double periodMs;
    private final long validMask;
    private final int localHeapMask;
    private int sequence, base = -1, width, height, uploaded;
    private long persistent, cpuBegin, interval;
    private boolean rendered, closed;

    static GpuProfile open(VulkanDevice device) {
        if (!Boolean.getBoolean("voxel.profile")) return null;
        try (MemoryStack s = MemoryStack.stackPush()) {
            var physical = device.vkDevice().getPhysicalDevice();
            var count = s.mallocInt(1);
            vkGetPhysicalDeviceQueueFamilyProperties(physical, count, null);
            var families = VkQueueFamilyProperties.calloc(count.get(0), s);
            vkGetPhysicalDeviceQueueFamilyProperties(physical, count, families);
            int bits = families.get(device.graphicsQueue().queueFamilyIndex()).timestampValidBits();
            if (bits == 0) throw new IOException("No timestamp support on graphics queue");
            var memory = VkPhysicalDeviceMemoryProperties.calloc(s);
            vkGetPhysicalDeviceMemoryProperties(physical, memory);
            int localMask = 0;
            for (int i = 0; i < memory.memoryHeapCount(); i++) {
                if ((memory.memoryHeaps(i).flags() & VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) != 0) localMask |= 1 << i;
            }
            var out = new PrintWriter(Files.newBufferedWriter(Path.of("voxel-gpu.csv")));
            return new GpuProfile(device, out, bits, localMask);
        } catch (IOException | RuntimeException e) {
            LoggerFactory.getLogger(GpuProfile.class).warn("GPU profile disabled", e);
            return null;
        }
    }

    private GpuProfile(VulkanDevice device, PrintWriter out, int bits, int localMask) {
        super(device, SLOT_COUNT * MARKS);
        this.device = device;
        csv = out;
        validMask = -1L >>> (64 - bits);
        localHeapMask = localMask;
        periodMs = device.getDeviceInfo().timestampPeriod() * 1e-6;
        csv.print("frame,unix_ms,scene,width,height,cpu_interval_ms,cpu_record_ms,gpu_frame_ms,before_ms,upload_ms,");
        for (Pass pass : Pass.ORDER) csv.print(pass.name + "_ms,");
        csv.println("copy_ms,after_ms,upload_bytes,hybrid_bytes,vma_local_allocated_bytes,vma_local_reserved_bytes");
    }

    void begin() {
        int slot = sequence++ % SLOT_COUNT;
        if (closed || inFlight[slot]) {
            base = -1;
            return;
        }
        long now = System.nanoTime();
        interval = cpuBegin == 0 ? 0 : now - cpuBegin;
        cpuBegin = now;
        rendered = false;
        base = slot * MARKS;
        vkResetQueryPool(device.vkDevice(), vkQueryPool(), base + 1, MARKS - 2);
        device.createCommandEncoder().writeTimestamp(this, base);
    }

    void mark(VkCommandBuffer cmd, int id) {
        if (base >= 0 && !rendered) {
            vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, vkQueryPool(), base + id);
        }
    }

    void record(int w, int h, int uploaded, long persistent) {
        this.width = w;
        this.height = h;
        this.uploaded = uploaded;
        this.persistent = persistent;
        rendered = true;
    }

    void end() {
        if (base < 0) return;
        var encoder = device.createCommandEncoder();
        int offset = base;
        base = -1;
        encoder.writeTimestamp(this, offset + MARKS - 1);
        int slot = offset / MARKS;
        inFlight[slot] = true;
        if (!rendered) {
            encoder.queueForDestroy(() -> inFlight[slot] = false);
            return;
        }
        var row = new Row(sequence, System.currentTimeMillis(), System.getProperty("voxel.scene", "game"),
            width, height, interval, System.nanoTime() - cpuBegin, uploaded, persistent);
        encoder.queueForDestroy(() -> {
            inFlight[slot] = false;
            if (!closed) write(offset, row);
        });
    }

    private record Row(int id, long ms, String scene, int width, int height, long interval, long record,
                       int uploadBytes, long ownedBytes) {}

    private void write(int offset, Row row) {
        var ticks = getValues(offset, MARKS);
        for (var value : ticks) if (value.isEmpty()) return;
        long allocated = 0, reserved = 0;
        try (MemoryStack s = MemoryStack.stackPush()) {
            var budgets = VmaBudget.calloc(VK_MAX_MEMORY_HEAPS, s);
            vmaGetHeapBudgets(device.vma(), budgets);
            for (int i = 0; i < VK_MAX_MEMORY_HEAPS; ++i) {
                if ((localHeapMask & (1 << i)) == 0) continue;
                allocated += budgets.get(i).statistics().allocationBytes();
                reserved += budgets.get(i).statistics().blockBytes();
            }
        }
        long frame = (ticks[MARKS - 1].getAsLong() - ticks[0].getAsLong()) & validMask;
        line.setLength(0);
        line.append(row.id).append(',').append(row.ms).append(',').append(row.scene.replace(',', '_'))
            .append(',').append(row.width).append(',').append(row.height);
        millis(row.interval * 1e-6);
        millis(row.record * 1e-6);
        millis(frame * periodMs);
        for (int i = 1; i < MARKS; ++i) {
            long delta = (ticks[i].getAsLong() - ticks[i - 1].getAsLong()) & validMask;
            millis(delta * periodMs);
        }
        csv.println(line.append(',').append(row.uploadBytes).append(',').append(row.ownedBytes)
            .append(',').append(allocated).append(',').append(reserved));
        if (row.id % 32 == 0) csv.flush();
    }

    private void millis(double value) {
        line.append(',').append(Math.round(value * 10_000) / 10_000.0);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        csv.close();
        super.close();
    }
}
