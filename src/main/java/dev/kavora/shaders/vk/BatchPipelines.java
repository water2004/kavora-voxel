package dev.kavora.shaders.vk;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.function.Consumer;
import java.util.concurrent.CancellationException;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import static dev.kavora.shaders.KavoraShaders.LOG;
import static dev.kavora.shaders.vk.VulkanChecks.check;
import static org.lwjgl.vulkan.KHRPushDescriptor.*;
import static org.lwjgl.vulkan.VK12.*;

/** The entire graph uses one descriptor set and one push-constant layout. */
final class BatchPipelines {
    final int inputSlot, arenaSlot;
    final byte[] weights;
    private final VkDevice device;
    private final long[] kernels;
    private long set, layout;
    final BatchProgram model;
    final DeviceProfile profile;

    static BatchPipelines prepare(PackSpec spec,DeviceProfile profile,Consumer<String> stage) {
        if (!spec.hasBatch() || !profile.matrices()) return null;
        try {
            var result = new BatchPipelines(spec,profile,stage);
            LOG.info("Compute batch uses VK_KHR_cooperative_matrix {}",profile.matrix);
            return result;
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (IOException | RuntimeException unavailable) {
            LOG.warn("Cannot prepare optional compute batch for {}",spec.id,unavailable);
            return null;
        }
    }

    private BatchPipelines(PackSpec spec,DeviceProfile profile, Consumer<String> stage) throws IOException {
        this.profile = profile;
        device = profile.backend.vkDevice();
        var batch=spec.data.batch;
        model=spec.program;
        kernels=new long[model.kernels().length];
        weights=java.nio.file.Files.readAllBytes(spec.file(model.data()));
        inputSlot=spec.slot(batch.input());
        arenaSlot=spec.slot(batch.arena());
        try (var s = MemoryStack.stackPush()) {
            var id=s.mallocLong(1);
            var bindings=VkDescriptorSetLayoutBinding.calloc(2,s);
            for(int i=0;i<2;i++) bindings.get(i).binding(i==0 ? batch.input() : batch.arena())
                    .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            var desc=VkDescriptorSetLayoutCreateInfo.calloc(s).sType$Default()
                    .flags(VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR).pBindings(bindings);
            check(vkCreateDescriptorSetLayout(device,desc,null,id),"batch descriptors");
            set=id.get(0);
            var info=VkPipelineLayoutCreateInfo.calloc(s).sType$Default().pSetLayouts(s.longs(set))
                    .pPushConstantRanges(VkPushConstantRange.calloc(1,s).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT).size(64));
            check(vkCreatePipelineLayout(device,info,null,id),"batch layout");
            layout=id.get(0);
            for(int k=0;k<kernels.length;k++) {
                var op=model.kernels()[k];
                stage.accept(op.shader());
                kernels[k]=pipeline(spec,op,profile.matrix);
            }
        } catch (IOException | RuntimeException | Error failure) {
            destroy();
            throw failure;
        }
    }

    private long pipeline(PackSpec spec,BatchProgram.Kernel op, CooperativeMatrix matrix) throws IOException {
        String file=op.shader();
        long module=0;
        ByteBuffer code=null;
        try (var compiler=new ShaderCompiler(); var s=MemoryStack.stackPush()) {
            byte[] data=compiler.compile(file,new ShaderSources(spec,null).batch(file),
                    org.lwjgl.util.shaderc.Shaderc.shaderc_compute_shader);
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

    void dispatch(VkCommandBuffer cmd, MemoryStack s, VkWriteDescriptorSet.Buffer frame, BatchProgram.Plan plan) {
        var writes=VkWriteDescriptorSet.malloc(2,s);
        writes.get(0).set(frame.get(inputSlot));
        writes.get(1).set(frame.get(arenaSlot));
        vkCmdPushDescriptorSetKHR(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,layout,0,writes);
        var edge=VkMemoryBarrier.calloc(1,s).sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
                .dstAccessMask(VK_ACCESS_SHADER_READ_BIT|VK_ACCESS_SHADER_WRITE_BIT);
        var args=s.mallocInt(16);
        long current=0;
        for(var job:plan.jobs()) {
            if(current!=0) vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,0,edge,null,null);
            long next=kernels[job.kernel()];
            if(next!=current) vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,current=next);
            vkCmdPushConstants(cmd,layout,VK_SHADER_STAGE_COMPUTE_BIT,0,args.clear().put(job.args()).flip());
            vkCmdDispatch(cmd,job.x(),job.y(),job.z());
        }
    }

    void destroy() {
        for(long pipeline:kernels) vkDestroyPipeline(device,pipeline,null);
        vkDestroyPipelineLayout(device,layout,null);
        vkDestroyDescriptorSetLayout(device,set,null);
    }
}
