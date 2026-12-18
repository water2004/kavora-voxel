package dev.voxel.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import static dev.voxel.vk.VulkanChecks.check;
import static org.lwjgl.vulkan.VK12.*;

/** Compiled once per operation. Shared layout, descriptor reflection and push data
 * are handled by GraphPipelines. Only the backend command knows how to issue work. */
interface PipelineCommand {
    static PipelineCommand link(Program program,PackSpec spec,DeviceProfile device) {
        return program.graphics==null?DISPATCH:new GraphicsCommand(program.graphics,spec,device);
    }

    int point();
    long create(VkDevice device,MemoryStack stack,long layout,VkPipelineShaderStageCreateInfo.Buffer stages);
    void record(VkCommandBuffer cmd,MemoryStack stack,GraphPlan.Operation op,PackResources resources);
    default void accesses(GraphAccess.Builder access) {}
    default boolean conflicts(int binding) { return false; }

    PipelineCommand DISPATCH=new PipelineCommand() {
        public int point() { return VK_PIPELINE_BIND_POINT_COMPUTE; }

        public long create(VkDevice device,MemoryStack s,long layout,VkPipelineShaderStageCreateInfo.Buffer stages) {
            var result=s.mallocLong(1);
            var pipeline=VkComputePipelineCreateInfo.calloc(1,s).sType$Default().layout(layout).stage(stages.get(0));
            check(vkCreateComputePipelines(device,VK_NULL_HANDLE,pipeline,null,result),"compute pipeline");
            return result.get(0);
        }

        public void record(VkCommandBuffer cmd,MemoryStack s,GraphPlan.Operation op,PackResources resources) {
            vkCmdDispatch(cmd,op.count(0),op.count(1),op.count(2));
        }
    };
}
