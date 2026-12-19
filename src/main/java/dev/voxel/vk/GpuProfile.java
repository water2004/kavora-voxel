package dev.voxel.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanQueryPool;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.ByteBuffer;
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
    private final int marks, passCount;
    private final GraphPlan plan;
    private final boolean voxelCloud;
    private Schedule schedule;
    private final boolean summary;
    private final VulkanDevice device;
    private final PrintWriter csv;
    private final StringBuilder line = new StringBuilder(192);
    private final boolean[] inFlight = new boolean[SLOT_COUNT];
    private final double periodMs;
    private final long validMask;
    private final int localHeapMask;
    private final boolean isolated = Boolean.getBoolean("voxel.profile.isolate");
    private final boolean memoryBudget;
    private long heapUsage = -1, heapBudget = -1;
    private int sequence, base = -1, width, height, uploaded;
    private long persistent, cpuBegin, interval;
    private boolean rendered, closed;
    private int nextLate;
    private long worldStart, localTime, distantTime;
    private int pending;
    int distantBytes;

    static GpuProfile open(VulkanDevice device, GraphPlan plan) {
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
            boolean budget = hasMemoryBudget(physical);
            var out = new PrintWriter(Files.newBufferedWriter(Path.of("voxel-gpu.csv")));
            return new GpuProfile(device,out,bits,localMask,budget,plan,Boolean.getBoolean("voxel.profile.summary"));
        } catch (IOException | RuntimeException e) {
            LoggerFactory.getLogger(GpuProfile.class).warn("GPU profile disabled", e);
            return null;
        }
    }

    private static boolean hasMemoryBudget(VkPhysicalDevice physical) {
        try (MemoryStack s = MemoryStack.stackPush()) {
            var count = s.mallocInt(1);
            if (vkEnumerateDeviceExtensionProperties(physical, (ByteBuffer) null, count, null) != VK_SUCCESS) return false;
            // Device extension lists can be larger than LWJGL's per-thread stack.
            try (var extensions = VkExtensionProperties.calloc(count.get(0))) {
                if (vkEnumerateDeviceExtensionProperties(physical, (ByteBuffer) null, count, extensions) != VK_SUCCESS) return false;
                for (var extension : extensions) {
                    if (EXTMemoryBudget.VK_EXT_MEMORY_BUDGET_EXTENSION_NAME.equals(extension.extensionNameString())) return true;
                }
            }
            return false;
        }
    }

    private GpuProfile(VulkanDevice device, PrintWriter out, int bits, int localMask, boolean budget,
                       GraphPlan plan, boolean summary) {
        super(device, SLOT_COUNT * ((summary?1:plan.timeline.size())+9));
        this.summary=summary;
        this.plan=plan;
        voxelCloud=plan.timeline.contains("cloud_trace");
        passCount=plan.timeline.size();
        marks=(summary?1:passCount)+9;
        this.device = device;
        csv = out;
        validMask = -1L >>> (64 - bits);
        localHeapMask = localMask;
        memoryBudget = budget;
        periodMs = device.getDeviceInfo().timestampPeriod() * 1e-6;
        csv.print("frame,unix_ms,scene,width,height,cpu_interval_ms,cpu_record_ms,gpu_frame_ms,before_ms,upload_ms,");
        if (summary) csv.print("graph_ms,");
        else for (String stage:plan.timeline) csv.print(stage+"_ms,");
        csv.println("copy_ms,late_world_ms,frame_generation_ms,hud_ms,defer_present_ms,after_ms,upload_bytes,hybrid_bytes,vma_local_allocated_bytes,vma_local_reserved_bytes,"
            + "driver_local_usage_bytes,driver_local_budget_bytes,isolated,"
            + "cpu_local_ms,cpu_distant_ms,distant_upload_bytes,pending_chunks,"
            + "trace_w,trace_h,layer_w,layer_h,sky_stride,matrix_batch,map_update,"
            + "clip_scroll,clip_relight,graph_fresh,executed_passes");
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
        nextLate = marks - 5;
        base = slot * marks;
        vkResetQueryPool(device.vkDevice(), vkQueryPool(), base + 1, marks - 2);
        device.createCommandEncoder().writeTimestamp(this, base);
    }

    // CPU intervals include client extraction, recoloring and upload
    // staging. Archive compression and disk I/O run on their own thread.
    void beginWorld() {
        worldStart = System.nanoTime();
        distantBytes = 0;
    }

    void beginDistant() {
        long now = System.nanoTime();
        localTime = now - worldStart;
        worldStart = now;
    }

    void endWorld(int pending) {
        this.pending = pending;
        distantTime = System.nanoTime() - worldStart;
    }

    void mark(VkCommandBuffer cmd, int id) {
        if (base >= 0 && !rendered) {
            // No timestamp commands between passes when measuring overlap.
            if (summary && id>2) {
                if (id<passCount+2) return;
                id-=passCount-1;
            }
            // Some drivers account a short dispatch to the next interval even
            // at BOTTOM_OF_PIPE. Request full isolation only for attribution:
            // each timestamp then includes the cost of an extra global barrier.
            if (isolated) {
                try (MemoryStack s = MemoryStack.stackPush()) {
                    VulkanCommandEncoder.memoryBarrier(cmd, s);
                }
            }
            vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, vkQueryPool(), base + id);
        }
    }

    // Snapshot while recording: plan and its operations will already describe
    // another frame by the time the queue retires this one. A tiny timestamp
    // interval is not sufficient to distinguish a skipped pass from a dispatch.
    private record Schedule(int traceW, int traceH, int layerW, int layerH,
                            int stride, int matrix, int updateMap, int scroll,
                            int relight, int fresh, boolean[] executed) {
        void appendTo(StringBuilder line) {
            line.append(',').append(traceW).append(',').append(traceH)
                .append(',').append(layerW).append(',').append(layerH)
                .append(',').append(stride).append(',').append(matrix).append(',').append(updateMap)
                .append(',').append(scroll).append(',').append(relight).append(',').append(fresh);
            // One bit per graph pass in header order, between upload_ms and copy_ms.
            line.append(",p");
            for (boolean ran : executed) line.append(ran ? '1' : '0');
        }
    }

    private Schedule snapshot() {
        var v = plan.vars;
        var ran = new boolean[summary ? 0 : plan.operations.length];
        for (int i = 0; i < ran.length; i++) ran[i] = plan.operations[i].executed;
        return new Schedule((int)v.get(voxelCloud ? "cloudW" : "cw"),
            (int)v.get(voxelCloud ? "cloudH" : "ch"), (int)v.get("cw"), (int)v.get("ch"),
            (int)v.get("stride"), (int)v.get("matrix"), (int)v.get("updateMap"),
            voxelCloud ? (int)v.get("cloudScroll") : -1, voxelCloud ? (int)v.get("cloudRelight") : -1,
            (int)v.get("fresh"), ran);
    }

    void record(int w, int h, int uploaded, long persistent) {
        if (base >= 0) schedule = snapshot();
        this.width = w;
        this.height = h;
        this.uploaded = uploaded;
        this.persistent = persistent;
        rendered = true;
    }

    // Real command boundaries after the world pass. Missing stages (e.g.
    // disabled FG or a skipped swapchain image) must not leave holes in a slot.
    void late(int stage) {
        if (base < 0 || !rendered) return;
        var encoder = device.createCommandEncoder();
        while (nextLate <= marks - 5 + stage) encoder.writeTimestamp(this,base+nextLate++);
    }

    void end() {
        late(3);
        if (base < 0) return;
        var encoder = device.createCommandEncoder();
        int offset = base;
        base = -1;
        encoder.writeTimestamp(this, offset + marks - 1);
        int slot = offset / marks;
        inFlight[slot] = true;
        if (!rendered) {
            encoder.queueForDestroy(() -> inFlight[slot] = false);
            return;
        }
        var row = new Row(sequence, System.currentTimeMillis(), System.getProperty("voxel.scene", "game"),
            width, height, interval, System.nanoTime() - cpuBegin, uploaded, persistent,
            localTime, distantTime, distantBytes, pending, schedule);
        encoder.queueForDestroy(() -> {
            inFlight[slot] = false;
            if (!closed) write(offset, row);
        });
    }

    private record Row(int id, long ms, String scene, int width, int height, long interval, long record,
                       int uploadBytes, long ownedBytes, long localTime, long distantTime, int distantBytes, int pending,
                       Schedule schedule) {}

    private void write(int offset, Row row) {
        var ticks = getValues(offset, marks);
        for (var value : ticks) if (value.isEmpty()) return;
        long allocated = 0, reserved = 0;
        try (MemoryStack s = MemoryStack.stackPush()) {
            // Poll at retirement, at most once per 32 recorded frames. The
            // estimate covers the process, including allocations outside VMA.
            if (memoryBudget && (heapUsage < 0 || (row.id & 31) == 0)) {
                var budget = VkPhysicalDeviceMemoryBudgetPropertiesEXT.calloc(s).sType$Default();
                var memory = VkPhysicalDeviceMemoryProperties2.calloc(s).sType$Default().pNext(budget.address());
                vkGetPhysicalDeviceMemoryProperties2(device.vkDevice().getPhysicalDevice(), memory);
                heapUsage = heapBudget = 0;
                for (int i = 0; i < memory.memoryProperties().memoryHeapCount(); i++) {
                    if ((localHeapMask & (1 << i)) == 0) continue;
                    heapUsage += budget.heapUsage(i);
                    heapBudget += budget.heapBudget(i);
                }
            }
            var budgets = VmaBudget.calloc(VK_MAX_MEMORY_HEAPS, s);
            vmaGetHeapBudgets(device.vma(), budgets);
            for (int i = 0; i < VK_MAX_MEMORY_HEAPS; ++i) {
                if ((localHeapMask & (1 << i)) == 0) continue;
                allocated += budgets.get(i).statistics().allocationBytes();
                reserved += budgets.get(i).statistics().blockBytes();
            }
        }
        long frame = (ticks[marks - 1].getAsLong() - ticks[0].getAsLong()) & validMask;
        line.setLength(0);
        line.append(row.id).append(',').append(row.ms).append(',').append(row.scene.replace(',', '_'))
            .append(',').append(row.width).append(',').append(row.height);
        millis(row.interval * 1e-6);
        millis(row.record * 1e-6);
        millis(frame * periodMs);
        for (int i = 1; i < marks; ++i) {
            long delta = (ticks[i].getAsLong() - ticks[i - 1].getAsLong()) & validMask;
            millis(delta * periodMs);
        }
        line.append(',').append(row.uploadBytes).append(',').append(row.ownedBytes)
            .append(',').append(allocated).append(',').append(reserved)
            .append(',').append(heapUsage).append(',').append(heapBudget).append(',').append(isolated);
        millis(row.localTime * 1e-6);
        millis(row.distantTime * 1e-6);
        line.append(',').append(row.distantBytes).append(',').append(row.pending);
        row.schedule.appendTo(line);
        csv.println(line);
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
