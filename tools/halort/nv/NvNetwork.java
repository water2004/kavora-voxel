package dev.voxel.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.*;
import org.lwjgl.vulkan.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK12.*;

/** The fixed inference plan uses the game's command buffer and timestamp stream. */
final class NvNetwork {
    private record Job(Pass shader,int x,int y,int[] args) {}
    private final VulkanDevice gpu;
    private final Job[][] plans = new Job[4][];
    private final int span = Integer.getInteger("voxel.haloSpan");
    private static final int[] pattern = {0,1,2,3,0,1};
    private static final String[] labels = {"current","full","local","half"};
    private final long heap, allocation;
    private final int weightBytes, bytes;
    int mode;
    private int layout;

    NvNetwork(VulkanDevice gpu, VkCommandBuffer cmd, MemoryStack s, int width, int height) {
        this.gpu=gpu;
        byte[] file;
        try {
            file=Files.readAllBytes(Path.of(System.getProperty("voxel.haloDir"), "graph.bin"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        ByteBuffer b=ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN);
        if(b.getInt()!=0x31564e48 || b.getInt()!=(width+1)/2 || b.getInt()!=(height+1)/2)
            throw new IllegalArgumentException("NV graph and viewport differ");
        bytes=b.getInt();
        weightBytes=b.getInt();
        var packed=b.slice(b.position(),weightBytes);
        b.position(b.position()+weightBytes);
        for(int n=1;n<plans.length;n++) {
            Job[] jobs=plans[n]=new Job[b.getInt()];
            for(int i=0;i<jobs.length;i++){
                byte[] name=new byte[16];
                b.get(name);
                Pass shader=Pass.valueOf(new String(name, StandardCharsets.US_ASCII).trim().toUpperCase(Locale.ROOT));
                int x=b.getInt(), y=b.getInt();
                int[] constants=new int[16];
                for(int j=0;j<constants.length;j++) constants[j]=b.getInt();
                jobs[i]=new Job(shader,x,y,constants);
            }
        }
        if(b.hasRemaining()) throw new IllegalArgumentException("Invalid NV model format");
        var id=s.mallocLong(1);
        var alloc=s.mallocPointer(1);
        var request=VmaAllocationCreateInfo.calloc(s).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
        var info=VkBufferCreateInfo.calloc(s).sType$Default().size(bytes)
            .usage(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT|VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        ComputeKernels.check(vmaCreateBuffer(gpu.vma(),info,request,id,alloc,null),"HaloRT feature heap");
        heap=id.get(0);
        allocation=alloc.get(0);
        var buffer=MemoryUtil.memAlloc(65536);
        try {
            for(int i=0;i<weightBytes;i+=buffer.capacity()) {
                int count=Math.min(buffer.capacity(), weightBytes-i);
                buffer.clear().put(packed.slice(i,count)).flip();
                vkCmdUpdateBuffer(cmd,heap,i,buffer);
            }
        } finally {
            MemoryUtil.memFree(buffer);
        }
    }

    void bind(VkWriteDescriptorSet target,MemoryStack s) {
        target.descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
            .pBufferInfo(VkDescriptorBufferInfo.calloc(1,s).buffer(heap).range(bytes));
    }

    void begin(VkCommandBuffer cmd, MemoryStack s, String scene, int age) {
        mode=scene.equals("warmup") ? 0 : pattern[((age-1)/span)%pattern.length];
        System.setProperty("voxel.haloSample",labels[mode]);
        if(mode==0 || layout==mode) return;
        // The stride changes across modes. Re-establish the zero halo
        // once; compatible scratch slots never write each other's border.
        VulkanCommandEncoder.memoryBarrier(cmd,s);
        vkCmdFillBuffer(cmd,heap,weightBytes,bytes-weightBytes,0);
        layout=mode;
    }

    void run(VkCommandBuffer cmd, MemoryStack s, ComputeKernels kernels, VkWriteDescriptorSet.Buffer sets, Pass pass) {
        Job[] jobs=plans[mode];
        int begin, end;
        switch(pass) {
            case NV_PREPARE -> { begin=0; end=1; }
            case NV_CONV16 -> { begin=1; end=2; }
            case HALO_NETWORK -> { begin=2; end=jobs.length-1; }
            case NV_FINISH -> { begin=jobs.length-1; end=jobs.length; }
            default -> throw new IllegalStateException();
        }
        var edge=VkMemoryBarrier.calloc(1,s).sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
            .dstAccessMask(VK_ACCESS_SHADER_READ_BIT|VK_ACCESS_SHADER_WRITE_BIT);
        var args=s.mallocInt(16);
        for(int i=begin;i<end;i++) {
            if(i>begin) vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,0,edge,null,null);
            Job job=jobs[i];
            kernels.constants(cmd,job.shader,args.clear().put(job.args).flip());
            kernels.run(cmd,job.shader,sets,job.x*8,job.y*8);
        }
    }

    void release(VulkanCommandEncoder encoder) {
        encoder.queueForDestroy(()->vmaDestroyBuffer(gpu.vma(),heap,allocation));
    }
}
