package dev.kavora.shaders.vk;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.*;
import org.lwjgl.vulkan.*;

import static dev.kavora.shaders.KavoraShaders.LOG;
import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK12.*;

/** A view owns just its active resolution. The encoder retires prior sizes. */
final class BatchWorkspace {
    private final BatchPipelines pipelines;
    private final VulkanDevice device;
    private final int mode;
    private final VulkanCommandEncoder encoder;
    private int width, height;
    private long buffer, allocation, inputOffset;
    private BatchProgram.Plan plan;
    long allocatedBytes;

    BatchWorkspace(BatchPipelines pipelines, VulkanDevice device, VulkanCommandEncoder encoder, int mode) {
        this.pipelines=pipelines;
        this.device=device;
        this.mode=mode;
        this.encoder=encoder;
    }

    boolean available() { return pipelines!=null && (width==0 || buffer!=0); }

    boolean prepare(VkCommandBuffer cmd, MemoryStack s, int w, int h) {
        if(pipelines==null) return false;
        if(width==w && height==h) return buffer!=0;
        release();
        width=w;
        height=h;
        var candidate=pipelines.model.plan(w,h,mode);
        if(!allocate(s,candidate)) {
            LOG.warn("Insufficient GPU budget at {}x{}, disabling optional compute batch",w,h);
            return false;
        }
        plan=candidate;
        upload(cmd,s);
        LOG.info("Compute batch {}x{}, {} MiB",w,h,allocatedBytes>>20);
        return true;
    }

    private boolean allocate(MemoryStack s, BatchProgram.Plan candidate) {
        DeviceProfile limits = pipelines.profile;
        if (candidate.arenaBytes() < pipelines.weights.length || candidate.inputBytes()<4
                || (candidate.arenaBytes()&3)!=0 || (pipelines.weights.length&3)!=0) return false;
        if (candidate.arenaBytes() > limits.storageRange || candidate.inputBytes() > limits.storageRange) return false;
        inputOffset=Math.ceilDiv(candidate.arenaBytes(),limits.storageAlignment)*limits.storageAlignment;
        long bytes=inputOffset+candidate.inputBytes();
        if(bytes>limits.allocationLimit) return false;
        var id=s.mallocLong(1);
        var alloc=s.mallocPointer(1);
        var info=VkBufferCreateInfo.calloc(s).sType$Default().size(bytes)
                .usage(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT|VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        var request=VmaAllocationCreateInfo.calloc(s).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE)
                .flags(VMA_ALLOCATION_CREATE_WITHIN_BUDGET_BIT);
        var actual=VmaAllocationInfo.calloc(s);
        int result=vmaCreateBuffer(device.vma(),info,request,id,alloc,actual);
        if(result==VK_ERROR_OUT_OF_DEVICE_MEMORY || result==VK_ERROR_OUT_OF_HOST_MEMORY) return false;
        VulkanChecks.check(result,"compute batch arena");
        buffer=id.get(0);
        allocation=alloc.get(0);
        allocatedBytes=actual.size();
        return true;
    }

    private void upload(VkCommandBuffer cmd, MemoryStack s) {
        byte[] weights=pipelines.weights;
        var data=MemoryUtil.memAlloc(weights.length);
        try {
            var source=encoder.transientMemory().uploadStaging(data.put(weights).flip(),4,GpuBuffer.USAGE_COPY_SRC);
            var copy=VkBufferCopy.calloc(1,s).srcOffset(source.offset()).size(weights.length);
            vkCmdCopyBuffer(cmd,((VulkanGpuBuffer)source.buffer()).vkBuffer(),buffer,copy);
            // Only the borders persist. Equal-shaped tensors reuse each
            // other's interior without writing over those zero texels.
            if (plan.arenaBytes()>weights.length) vkCmdFillBuffer(cmd,buffer,weights.length,plan.arenaBytes()-weights.length,0);
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    void clearHeader(VkCommandBuffer cmd) {
        vkCmdFillBuffer(cmd,buffer,inputOffset,Integer.BYTES,0);
    }

    void bind(MemoryStack s, VkWriteDescriptorSet.Buffer frame) {
        frame.get(pipelines.inputSlot).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .pBufferInfo(VkDescriptorBufferInfo.calloc(1,s).buffer(buffer).offset(inputOffset).range(plan.inputBytes()));
        frame.get(pipelines.arenaSlot).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .pBufferInfo(VkDescriptorBufferInfo.calloc(1,s).buffer(buffer).range(plan.arenaBytes()));
    }

    void run(VkCommandBuffer cmd, MemoryStack s, VkWriteDescriptorSet.Buffer frame) {
        pipelines.dispatch(cmd,s,frame,plan);
    }

    void release() {
        if(buffer!=0) {
            long old=buffer, memory=allocation;
            encoder.queueForDestroy(()->vmaDestroyBuffer(device.vma(),old,memory));
        }
        width=height=0;
        plan=null;
        buffer=allocation=allocatedBytes=0;
    }

}
