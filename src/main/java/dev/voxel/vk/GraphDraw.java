package dev.voxel.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import static dev.voxel.vk.VulkanChecks.check;
import static org.lwjgl.vulkan.KHRDynamicRendering.*;
import static org.lwjgl.vulkan.VK12.*;

/** Procedural graphics pass. Vertex fetch, projection and material policy belong to the pack. */
final class GraphDraw {
    static long pipeline(VkDevice device,MemoryStack s,long layout,long vert,long frag,Pass.Draw draw) {
        var handle=s.mallocLong(1);
        var stages=VkPipelineShaderStageCreateInfo.calloc(2,s);
        var entry=s.UTF8("main");
        stages.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT).module(vert).pName(entry);
        stages.get(1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(frag).pName(entry);
        boolean depth=draw.depth>=0;
        var format=VkPipelineRenderingCreateInfo.calloc(s).sType$Default();
        if (depth) format.depthAttachmentFormat(VK_FORMAT_D32_SFLOAT);
        int compare=switch(draw.compare) {
            case less -> VK_COMPARE_OP_LESS;
            case greater -> VK_COMPARE_OP_GREATER;
            case lessEqual -> VK_COMPARE_OP_LESS_OR_EQUAL;
            case greaterEqual -> VK_COMPARE_OP_GREATER_OR_EQUAL;
        };
        int n=draw.colors.length;
        var blend=VkPipelineColorBlendAttachmentState.calloc(n,s);
        if (n>0) {
            var formats=s.mallocInt(n);
            for (int i=0;i<n;i++) {
                formats.put(i,PackResources.format(draw.targets[i].format));
                var color=blend.get(i).colorWriteMask(15);
                if (draw.blend!=Pass.Blend.replace) {
                    boolean alpha=draw.blend==Pass.Blend.alpha;
                    color.blendEnable(true)
                            .srcColorBlendFactor(alpha?VK_BLEND_FACTOR_SRC_ALPHA:VK_BLEND_FACTOR_ONE)
                            .dstColorBlendFactor(alpha?VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA:VK_BLEND_FACTOR_ONE)
                            .srcAlphaBlendFactor(VK_BLEND_FACTOR_ONE)
                            .dstAlphaBlendFactor(alpha?VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA:VK_BLEND_FACTOR_ONE);
                }
            }
            format.pColorAttachmentFormats(formats);
        }
        var graphics = VkGraphicsPipelineCreateInfo.calloc(1,s).sType$Default().layout(layout)
                .pNext(format.address()).pStages(stages)
                .pVertexInputState(VkPipelineVertexInputStateCreateInfo.calloc(s).sType$Default())
                .pInputAssemblyState(VkPipelineInputAssemblyStateCreateInfo.calloc(s).sType$Default()
                        .topology(draw.topology==Pass.Topology.strip?VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP:VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST))
                .pViewportState(VkPipelineViewportStateCreateInfo.calloc(s).sType$Default().viewportCount(1).scissorCount(1))
                .pRasterizationState(VkPipelineRasterizationStateCreateInfo.calloc(s).sType$Default().lineWidth(1)
                        .cullMode(VK_CULL_MODE_NONE).frontFace(VK_FRONT_FACE_CLOCKWISE))
                .pMultisampleState(VkPipelineMultisampleStateCreateInfo.calloc(s).sType$Default()
                        .rasterizationSamples(VK_SAMPLE_COUNT_1_BIT))
                .pDepthStencilState(VkPipelineDepthStencilStateCreateInfo.calloc(s).sType$Default()
                        .depthTestEnable(depth).depthWriteEnable(depth).depthCompareOp(compare))
                .pColorBlendState(VkPipelineColorBlendStateCreateInfo.calloc(s).sType$Default().pAttachments(blend))
                .pDynamicState(VkPipelineDynamicStateCreateInfo.calloc(s).sType$Default()
                        .pDynamicStates(s.ints(VK_DYNAMIC_STATE_VIEWPORT,VK_DYNAMIC_STATE_SCISSOR)));
        check(vkCreateGraphicsPipelines(device,VK_NULL_HANDLE,graphics,null,handle),"graph graphics pipeline");
        return handle.get(0);
    }

    private static void sync(VkCommandBuffer cmd,MemoryStack s) {
        int stages=VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT|VK_PIPELINE_STAGE_VERTEX_SHADER_BIT|
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT|VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT|
                VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT|VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
        int writes=VK_ACCESS_SHADER_WRITE_BIT|VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT|
                VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
        var edge=VkMemoryBarrier.calloc(1,s).sType$Default().srcAccessMask(writes)
                .dstAccessMask(writes|VK_ACCESS_SHADER_READ_BIT|VK_ACCESS_COLOR_ATTACHMENT_READ_BIT|
                        VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT);
        vkCmdPipelineBarrier(cmd,stages,stages,0,edge,null,null);
    }

    static void begin(VkCommandBuffer cmd,MemoryStack s,Pass.Draw draw,PackResources resources) {
        var rect=VkRect2D.calloc(1,s);
        var colors=VkRenderingAttachmentInfo.calloc(draw.colors.length,s);
        var info=VkRenderingInfo.calloc(s).sType$Default().layerCount(1);
        for (int i=0;i<draw.targets.length;i++) {
            var t=resources.target(draw.targets[i].binding);
            if (i==0) rect.extent().set(t.plan.w,t.plan.h);
            if (t.plan.w<=0 || t.plan.w!=rect.extent().width() || t.plan.h!=rect.extent().height())
                throw new IllegalArgumentException("Missing or mismatched draw target "+t.plan.image.binding);
            boolean depth=i==draw.colors.length;
            var attachment=depth?VkRenderingAttachmentInfo.calloc(s):colors.get(i);
            attachment.sType$Default().imageView(t.frames[t.current].view()).imageLayout(VK_IMAGE_LAYOUT_GENERAL)
                    .loadOp(draw.load?VK_ATTACHMENT_LOAD_OP_LOAD:VK_ATTACHMENT_LOAD_OP_CLEAR)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE);
            if (depth) {
                boolean reverse=draw.compare==Pass.Compare.greater || draw.compare==Pass.Compare.greaterEqual;
                attachment.clearValue().depthStencil().depth(reverse?0:1);
                info.pDepthAttachment(attachment);
            }
        }
        if (colors.hasRemaining()) info.pColorAttachments(colors);
        sync(cmd,s);
        vkCmdBeginRenderingKHR(cmd,info.renderArea(rect.get(0)));
        vkCmdSetViewport(cmd,0,VkViewport.calloc(1,s).width(rect.extent().width()).height(rect.extent().height()).maxDepth(1));
        vkCmdSetScissor(cmd,0,rect);
    }

    static void end(VkCommandBuffer cmd,MemoryStack s) {
        vkCmdEndRenderingKHR(cmd);
        sync(cmd,s);
    }
}
