package dev.voxel.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import static dev.voxel.vk.VulkanChecks.check;
import static org.lwjgl.vulkan.KHRDynamicRendering.*;
import static org.lwjgl.vulkan.VK12.*;

/** The distant surface window emits four storage-buffer vertices per instance. */
record SurfaceRaster(Program.Surface targets) implements PipelineCommand {
    public int point() { return VK_PIPELINE_BIND_POINT_GRAPHICS; }

    public long create(VkDevice device,MemoryStack s,long layout,VkPipelineShaderStageCreateInfo.Buffer stages) {
        var handle=s.mallocLong(1);
        var format=VkPipelineRenderingCreateInfo.calloc(s).sType$Default()
                .depthAttachmentFormat(VK_FORMAT_D32_SFLOAT)
                .pColorAttachmentFormats(s.ints(VK_FORMAT_R32G32B32A32_UINT));
        var blend=VkPipelineColorBlendAttachmentState.calloc(1,s)
                .colorWriteMask(VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT |
                        VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT);
        var graphics = VkGraphicsPipelineCreateInfo.calloc(1,s).sType$Default().layout(layout)
                .pNext(format.address()).pStages(stages)
                .pVertexInputState(VkPipelineVertexInputStateCreateInfo.calloc(s).sType$Default())
                .pInputAssemblyState(VkPipelineInputAssemblyStateCreateInfo.calloc(s).sType$Default()
                        .topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP))
                .pViewportState(VkPipelineViewportStateCreateInfo.calloc(s).sType$Default().viewportCount(1).scissorCount(1))
                .pRasterizationState(VkPipelineRasterizationStateCreateInfo.calloc(s).sType$Default().lineWidth(1)
                        .cullMode(VK_CULL_MODE_BACK_BIT).frontFace(VK_FRONT_FACE_CLOCKWISE))
                .pMultisampleState(VkPipelineMultisampleStateCreateInfo.calloc(s).sType$Default()
                        .rasterizationSamples(VK_SAMPLE_COUNT_1_BIT))
                .pDepthStencilState(VkPipelineDepthStencilStateCreateInfo.calloc(s).sType$Default()
                        .depthTestEnable(true).depthWriteEnable(true).depthCompareOp(VK_COMPARE_OP_GREATER_OR_EQUAL))
                .pColorBlendState(VkPipelineColorBlendStateCreateInfo.calloc(s).sType$Default().pAttachments(blend))
                .pDynamicState(VkPipelineDynamicStateCreateInfo.calloc(s).sType$Default()
                        .pDynamicStates(s.ints(VK_DYNAMIC_STATE_VIEWPORT,VK_DYNAMIC_STATE_SCISSOR)));
        check(vkCreateGraphicsPipelines(device,VK_NULL_HANDLE,graphics,null,handle),"graph graphics pipeline");
        return handle.get(0);
    }

    public void record(VkCommandBuffer cmd,MemoryStack s,GraphPlan.Operation op,RenderResources resources) {
        var color=resources.target(targets.color());
        var depth=resources.target(targets.depth());
        int w=color.plan.w,h=color.plan.h;
        if (w<=0 || h<=0 || w!=depth.plan.w || h!=depth.plan.h) throw new IllegalStateException("Surface extent mismatch");
        var rect=VkRect2D.calloc(1,s);
        rect.extent().set(w,h);
        var colors=VkRenderingAttachmentInfo.calloc(1,s).sType$Default()
                .imageView(color.frames[color.current].view()).imageLayout(VK_IMAGE_LAYOUT_GENERAL)
                .loadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).storeOp(VK_ATTACHMENT_STORE_OP_STORE);
        var z=VkRenderingAttachmentInfo.calloc(s).sType$Default()
                .imageView(depth.frames[depth.current].view()).imageLayout(VK_IMAGE_LAYOUT_GENERAL)
                .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).storeOp(VK_ATTACHMENT_STORE_OP_STORE);
        z.clearValue().depthStencil().depth(0);
        var info=VkRenderingInfo.calloc(s).sType$Default().layerCount(1).renderArea(rect.get(0))
                .pColorAttachments(colors).pDepthAttachment(z);
        // Clearing depth is required even when the last model left the window.
        vkCmdBeginRenderingKHR(cmd,info);
        vkCmdSetViewport(cmd,0,VkViewport.calloc(1,s).width(w).height(h).maxDepth(1));
        vkCmdSetScissor(cmd,0,rect);
        if (op.count(1)>0) vkCmdDraw(cmd,op.count(0),op.count(1),0,0);
        vkCmdEndRenderingKHR(cmd);
    }
}
