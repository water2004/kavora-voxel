package dev.voxel.vk;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.function.Consumer;
import java.util.concurrent.CancellationException;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import static dev.voxel.KavoraVoxel.LOG;
import static dev.voxel.vk.ComputeKernels.check;
import static org.lwjgl.vulkan.KHRPushDescriptor.*;
import static org.lwjgl.vulkan.VK12.*;

/** The entire graph uses one descriptor set and one push-constant layout. */
final class CloudPipelines {
    static final int FEATURES=100, ARENA=101;
    static final int COUNT=CloudModel.Op.values().length;
    private final VkDevice device;
    private final long[] kernels = new long[COUNT];
    private long set, layout;
    final CloudModel model;
    final long maxRange, alignment;

    static CloudPipelines prepare(VkDevice device, Consumer<String> stage) {
        if (!device.getCapabilities().VK_KHR_cooperative_matrix) return null;
        var matrix=CloudMatrix.query(device.getPhysicalDevice());
        if (matrix==null) return null;
        try {
            var result = new CloudPipelines(device,matrix,stage);
            LOG.info("Cloud inference uses VK_KHR_cooperative_matrix {}",matrix);
            return result;
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (IOException | RuntimeException unavailable) {
            LOG.warn("Cannot prepare cloud inference, using two-stream illumination",unavailable);
            return null;
        }
    }

    private CloudPipelines(VkDevice device, CloudMatrix matrix, Consumer<String> stage) throws IOException {
        this.device=device;
        model=new CloudModel();
        try (var s=MemoryStack.stackPush()) {
            var properties=VkPhysicalDeviceProperties.calloc(s);
            vkGetPhysicalDeviceProperties(device.getPhysicalDevice(),properties);
            maxRange=Integer.toUnsignedLong(properties.limits().maxStorageBufferRange());
            alignment=properties.limits().minStorageBufferOffsetAlignment();
            var id=s.mallocLong(1);
            var bindings=VkDescriptorSetLayoutBinding.calloc(2,s);
            for(int i=0;i<2;i++) bindings.get(i).binding(i==0 ? FEATURES : ARENA)
                    .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            var desc=VkDescriptorSetLayoutCreateInfo.calloc(s).sType$Default()
                    .flags(VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR).pBindings(bindings);
            check(vkCreateDescriptorSetLayout(device,desc,null,id),"cloud descriptors");
            set=id.get(0);
            var info=VkPipelineLayoutCreateInfo.calloc(s).sType$Default().pSetLayouts(s.longs(set))
                    .pPushConstantRanges(VkPushConstantRange.calloc(1,s).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT).size(64));
            check(vkCreatePipelineLayout(device,info,null,id),"cloud layout");
            layout=id.get(0);
            for(var op:CloudModel.Op.values()) {
                stage.accept("cloud_scatter");
                kernels[op.ordinal()]=pipeline(op,matrix);
            }
        } catch (IOException | RuntimeException | Error failure) {
            destroy();
            throw failure;
        }
    }

    private long pipeline(CloudModel.Op op, CloudMatrix matrix) throws IOException {
        String file="/voxel/inference_"+op.shader()+".spv";
        long module=0;
        ByteBuffer code=null;
        try (var in=CloudPipelines.class.getResourceAsStream(file); var s=MemoryStack.stackPush()) {
            if(in==null) throw new IOException("Missing "+file);
            byte[] data=in.readAllBytes();
            code=MemoryUtil.memAlloc(data.length).put(data).flip();
            var id=s.mallocLong(1);
            check(vkCreateShaderModule(device,VkShaderModuleCreateInfo.calloc(s).sType$Default().pCode(code),null,id),file);
            module=id.get(0);
            var pc=VkComputePipelineCreateInfo.calloc(1,s).sType$Default().layout(layout);
            pc.stage().sType$Default().stage(VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(s.UTF8("main"));
            if(op.channels()!=0) {
                // SPIR-V 1.5 cooperative matrices require complete subgroups.
                pc.stage().flags(EXTSubgroupSizeControl.VK_PIPELINE_SHADER_STAGE_CREATE_REQUIRE_FULL_SUBGROUPS_BIT_EXT);
                var entries=VkSpecializationMapEntry.calloc(5,s);
                for(int i=0;i<5;i++) entries.get(i).constantID(i).offset(i*4).size(4);
                var values=s.malloc(20).putInt(matrix.lanes()).putInt(matrix.m()).putInt(matrix.n())
                        .putInt(matrix.k()).putInt(op.channels()).flip();
                pc.stage().pSpecializationInfo(VkSpecializationInfo.calloc(s).pMapEntries(entries).pData(values));
            }
            check(vkCreateComputePipelines(device,VK_NULL_HANDLE,pc,null,id),op+" pipeline");
            return id.get(0);
        } finally {
            if(module!=0) vkDestroyShaderModule(device,module,null);
            if(code!=null) MemoryUtil.memFree(code);
        }
    }

    void dispatch(VkCommandBuffer cmd, MemoryStack s, VkWriteDescriptorSet.Buffer frame, CloudModel.Plan plan) {
        var writes=VkWriteDescriptorSet.malloc(2,s);
        writes.get(0).set(frame.get(FEATURES));
        writes.get(1).set(frame.get(ARENA));
        vkCmdPushDescriptorSetKHR(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,layout,0,writes);
        var edge=VkMemoryBarrier.calloc(1,s).sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
                .dstAccessMask(VK_ACCESS_SHADER_READ_BIT|VK_ACCESS_SHADER_WRITE_BIT);
        var args=s.mallocInt(16);
        long current=0;
        // The two materials reuse the same weights and tensor arena. Their
        // feature planes and output pairs remain separate until composition.
        for(int layer=0;layer<2;layer++) for(var job:plan.jobs()) {
            if(current!=0) vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,0,edge,null,null);
            long next=kernels[job.op().ordinal()];
            if(next!=current) vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,current=next);
            vkCmdPushConstants(cmd,layout,VK_SHADER_STAGE_COMPUTE_BIT,0,args.clear().put(job.args()).put(13,layer).flip());
            vkCmdDispatch(cmd,job.x(),job.y(),job.z());
        }
    }

    void destroy() {
        for(long pipeline:kernels) vkDestroyPipeline(device,pipeline,null);
        vkDestroyPipelineLayout(device,layout,null);
        vkDestroyDescriptorSetLayout(device,set,null);
    }
}
