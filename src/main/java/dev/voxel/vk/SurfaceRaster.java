package dev.voxel.vk;

import java.io.IOException;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import static dev.voxel.vk.VulkanChecks.check;
import static org.lwjgl.vulkan.KHRDynamicRendering.*;
import static org.lwjgl.vulkan.KHRPushDescriptor.*;
import static org.lwjgl.vulkan.VK12.*;

/** One instanced quad stream, sharing the frame camera and the exact block atlas with compute. */
final class SurfaceRaster {
    static final int DEPTH = VK_FORMAT_D32_SFLOAT;
    final int colorFormat;
    private final VkDevice device;
    private long set, layout, pipeline;

    private final PackSpec spec;

    SurfaceRaster(PackSpec spec,VkDevice device, boolean lab) throws IOException {
        this.spec=spec;
        colorFormat = lab ? VK_FORMAT_R32G32B32A32_UINT : VK_FORMAT_R32G32_UINT;
        this.device = device;
        long vert = 0, frag = 0;
        try (MemoryStack s = MemoryStack.stackPush()) {
            vert = module(s,spec.data.raster.vertex());
            frag = module(s,spec.data.raster.fragment());
            var handle = s.mallocLong(1);
            var bindings = VkDescriptorSetLayoutBinding.calloc(4,s);
            bindings.get(0).binding(spec.binding(PackSpec.Input.camera)).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                    .stageFlags(VK_SHADER_STAGE_VERTEX_BIT);
            bindings.get(1).binding(spec.binding(PackSpec.Input.atlas)).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            bindings.get(2).binding(spec.binding(PackSpec.Input.models)).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .stageFlags(VK_SHADER_STAGE_VERTEX_BIT);
            bindings.get(3).binding(spec.binding(PackSpec.Input.labIndex)).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            var desc = VkDescriptorSetLayoutCreateInfo.calloc(s).sType$Default()
                    .flags(VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR).pBindings(bindings);
            check(vkCreateDescriptorSetLayout(device,desc,null,handle),"surface descriptors");
            set = handle.get(0);
            var info = VkPipelineLayoutCreateInfo.calloc(s).sType$Default().pSetLayouts(s.longs(set));
            check(vkCreatePipelineLayout(device,info,null,handle),"surface layout");
            layout = handle.get(0);
            var stages = VkPipelineShaderStageCreateInfo.calloc(2,s);
            var entry = s.UTF8("main");
            stages.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT).module(vert).pName(entry);
            stages.get(1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(frag).pName(entry);
            var format = VkPipelineRenderingCreateInfo.calloc(s).sType$Default()
                    .pColorAttachmentFormats(s.ints(colorFormat)).depthAttachmentFormat(DEPTH);
            var blend = VkPipelineColorBlendAttachmentState.calloc(1,s).colorWriteMask(15);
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
            check(vkCreateGraphicsPipelines(device,VK_NULL_HANDLE,graphics,null,handle),"surface pipeline");
            pipeline = handle.get(0);
        } catch (IOException | RuntimeException | Error e) {
            destroy();
            throw e;
        } finally {
            if (vert!=0) vkDestroyShaderModule(device,vert,null);
            if (frag!=0) vkDestroyShaderModule(device,frag,null);
        }
    }

    private long module(MemoryStack s, String name) throws IOException {
        try (var compiler = new ShaderCompiler()) {
            var bytes=compiler.compile(name,new ShaderSources(spec,null).surface(name),
                    org.lwjgl.util.shaderc.Shaderc.shaderc_glsl_infer_from_source);
            var code = MemoryUtil.memAlloc(bytes.length).put(bytes).flip();
            try {
                var handle = s.mallocLong(1);
                var info = VkShaderModuleCreateInfo.calloc(s).sType$Default().pCode(code);
                check(vkCreateShaderModule(device,info,null,handle),name);
                return handle.get(0);
            } finally {
                MemoryUtil.memFree(code);
            }
        }
    }

    void draw(VkCommandBuffer cmd, VkWriteDescriptorSet.Buffer frame, int width, int height,
              StorageImage data, StorageImage depth, int count) {
        try (MemoryStack s = MemoryStack.stackPush()) {
            var rect = VkRect2D.calloc(1,s);
            rect.extent().set(width,height);
            var color = VkRenderingAttachmentInfo.calloc(1,s).sType$Default()
                    .imageView(data.view()).imageLayout(VK_IMAGE_LAYOUT_GENERAL)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).storeOp(VK_ATTACHMENT_STORE_OP_STORE);
            var z = VkRenderingAttachmentInfo.calloc(s).sType$Default()
                    .imageView(depth.view()).imageLayout(VK_IMAGE_LAYOUT_GENERAL)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).storeOp(VK_ATTACHMENT_STORE_OP_STORE);
            var render = VkRenderingInfo.calloc(s).sType$Default().renderArea(rect.get(0)).layerCount(1)
                    .pColorAttachments(color).pDepthAttachment(z);
            vkCmdBeginRenderingKHR(cmd,render);
            vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,pipeline);
            vkCmdSetViewport(cmd,0,VkViewport.calloc(1,s).width(width).height(height).maxDepth(1));
            vkCmdSetScissor(cmd,0,rect);
            var writes = VkWriteDescriptorSet.malloc(4,s);
            writes.get(0).set(frame.get(spec.slot(PackSpec.Input.camera)));
            writes.get(1).set(frame.get(spec.slot(PackSpec.Input.atlas)));
            writes.get(2).set(frame.get(spec.slot(PackSpec.Input.models)));
            writes.get(3).set(frame.get(spec.slot(PackSpec.Input.labIndex)));
            vkCmdPushDescriptorSetKHR(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,layout,0,writes);
            vkCmdDraw(cmd,4,count,0,0);
            vkCmdEndRenderingKHR(cmd);
            var edge = VkMemoryBarrier.calloc(1,s).sType$Default()
                    .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
            vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT |
                            VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,0,edge,null,null);
        }
    }

    void destroy() {
        vkDestroyPipeline(device,pipeline,null);
        vkDestroyPipelineLayout(device,layout,null);
        vkDestroyDescriptorSetLayout(device,set,null);
    }
}
