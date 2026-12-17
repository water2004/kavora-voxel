package dev.voxel.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import static dev.voxel.vk.VulkanChecks.check;
import static org.lwjgl.vulkan.KHRDynamicRendering.*;
import static org.lwjgl.vulkan.VK12.*;

/** A linked raster state with no pack-specific attachment or geometry assumptions. */
final class GraphicsCommand implements PipelineCommand {
    private final GraphicsState state;
    private final PackSpec.Image[] targets;
    private final int[] streamSlots;

    GraphicsCommand(GraphicsState state,PackSpec spec,DeviceProfile device) {
        this.state=state;
        if (state.colors.length>device.maxColors || state.streams.length>device.maxStreams)
            throw new IllegalArgumentException("Too many color attachments or vertex bindings on this device");
        targets=new PackSpec.Image[state.colors.length+(state.depth==null?0:1)];
        for(int i=0;i<state.colors.length;i++) {
            var color=state.colors[i];
            if (!device.independentBlend && (color.blend!=state.colors[0].blend || !color.mask.equals(state.colors[0].mask)))
                throw new IllegalArgumentException("Different color states require vulkan.independentBlend");
            targets[i]=spec.data.image(color.target);
        }
        if (state.depth!=null) targets[state.colors.length]=spec.data.image(state.depth.target);
        streamSlots=new int[state.streams.length];
        for (int i=0;i<streamSlots.length;i++) {
            var stream=state.streams[i];
            streamSlots[i]=spec.slot(stream.buffer());
            if (stream.stride()>device.maxStride) throw new IllegalArgumentException("Vertex stride exceeds device limit");
            for(var a:stream.attributes())
                if (a.location()>=device.maxAttributes || a.offset()>device.maxAttributeOffset)
                    throw new IllegalArgumentException("Vertex attribute exceeds device limits");
        }
    }

    public int point() { return VK_PIPELINE_BIND_POINT_GRAPHICS; }

    public boolean conflicts(int binding) {
        for(var image:targets) if (image.binding==binding || image.sampled==binding) return true;
        return false;
    }

    private VkPipelineVertexInputStateCreateInfo vertexState(MemoryStack s) {
        var input=VkPipelineVertexInputStateCreateInfo.calloc(s).sType$Default();
        if (streamSlots.length==0) return input;
        int count=0;
        for(var stream:state.streams) count+=stream.attributes().length;
        var bindings=VkVertexInputBindingDescription.calloc(streamSlots.length,s);
        var attrs=VkVertexInputAttributeDescription.calloc(count,s);
        int at=0;
        for(int i=0;i<streamSlots.length;i++) {
            var stream=state.streams[i];
            bindings.get(i).binding(i).stride(stream.stride()).inputRate(stream.rate()==GraphicsState.Rate.vertex
                    ? VK_VERTEX_INPUT_RATE_VERTEX : VK_VERTEX_INPUT_RATE_INSTANCE);
            for (var a:stream.attributes()) {
                int fmt=switch(a.format()) {
                    case float1 -> VK_FORMAT_R32_SFLOAT;
                    case float2 -> VK_FORMAT_R32G32_SFLOAT;
                    case float3 -> VK_FORMAT_R32G32B32_SFLOAT;
                    case float4 -> VK_FORMAT_R32G32B32A32_SFLOAT;
                    case uint -> VK_FORMAT_R32_UINT;
                    case uint2 -> VK_FORMAT_R32G32_UINT;
                    case uint3 -> VK_FORMAT_R32G32B32_UINT;
                    case uint4 -> VK_FORMAT_R32G32B32A32_UINT;
                    case half2 -> VK_FORMAT_R16G16_SFLOAT;
                    case half4 -> VK_FORMAT_R16G16B16A16_SFLOAT;
                    case unorm8x4 -> VK_FORMAT_R8G8B8A8_UNORM;
                    case snorm8x4 -> VK_FORMAT_R8G8B8A8_SNORM;
                };
                attrs.get(at++).location(a.location()).binding(i).offset(a.offset()).format(fmt);
            }
        }
        return input.pVertexBindingDescriptions(bindings).pVertexAttributeDescriptions(attrs);
    }

    private static void colorState(GraphicsState.Color color,VkPipelineColorBlendAttachmentState out) {
        int mask=0;
        for (int i=0;i<color.mask.length();i++) mask|=1<<"rgba".indexOf(color.mask.charAt(i));
        out.colorWriteMask(mask);
        if (color.blend==GraphicsState.Blend.replace) return;
        int src=switch(color.blend) {
            case alpha -> VK_BLEND_FACTOR_SRC_ALPHA;
            case multiply -> VK_BLEND_FACTOR_DST_COLOR;
            default -> VK_BLEND_FACTOR_ONE;
        };
        int dst=switch(color.blend) {
            case additive -> VK_BLEND_FACTOR_ONE;
            case multiply -> VK_BLEND_FACTOR_ZERO;
            default -> VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
        };
        out.blendEnable(true).srcColorBlendFactor(src).dstColorBlendFactor(dst)
                .srcAlphaBlendFactor(VK_BLEND_FACTOR_ONE).dstAlphaBlendFactor(dst);
    }

    public long create(VkDevice device,MemoryStack s,long layout,VkPipelineShaderStageCreateInfo.Buffer stages) {
        var handle=s.mallocLong(1);
        boolean depth=state.depth!=null;
        var format=VkPipelineRenderingCreateInfo.calloc(s).sType$Default();
        if (depth) format.depthAttachmentFormat(PackResources.format(targets[state.colors.length].format));
        int compare=depth?switch(state.depth.compare) {
            case never -> VK_COMPARE_OP_NEVER;
            case less -> VK_COMPARE_OP_LESS;
            case equal -> VK_COMPARE_OP_EQUAL;
            case lessEqual -> VK_COMPARE_OP_LESS_OR_EQUAL;
            case greater -> VK_COMPARE_OP_GREATER;
            case notEqual -> VK_COMPARE_OP_NOT_EQUAL;
            case greaterEqual -> VK_COMPARE_OP_GREATER_OR_EQUAL;
            case always -> VK_COMPARE_OP_ALWAYS;
        }:VK_COMPARE_OP_ALWAYS;
        int n=state.colors.length;
        var blend=VkPipelineColorBlendAttachmentState.calloc(n,s);
        if (n>0) {
            var formats=s.mallocInt(n);
            for (int i=0;i<n;i++) {
                formats.put(i,PackResources.format(targets[i].format));
                colorState(state.colors[i],blend.get(i));
            }
            format.pColorAttachmentFormats(formats);
        }
        int topology=switch(state.topology) {
            case points -> VK_PRIMITIVE_TOPOLOGY_POINT_LIST;
            case lines -> VK_PRIMITIVE_TOPOLOGY_LINE_LIST;
            case lineStrip -> VK_PRIMITIVE_TOPOLOGY_LINE_STRIP;
            case triangles -> VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
            case triangleStrip -> VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP;
            case triangleFan -> VK_PRIMITIVE_TOPOLOGY_TRIANGLE_FAN;
        };
        int cull=switch(state.cull) {
            case none -> VK_CULL_MODE_NONE;
            case front -> VK_CULL_MODE_FRONT_BIT;
            case back -> VK_CULL_MODE_BACK_BIT;
        };
        int front=state.front==GraphicsState.Front.clockwise?VK_FRONT_FACE_CLOCKWISE:VK_FRONT_FACE_COUNTER_CLOCKWISE;
        var graphics = VkGraphicsPipelineCreateInfo.calloc(1,s).sType$Default().layout(layout)
                .pNext(format.address()).pStages(stages)
                .pVertexInputState(vertexState(s))
                .pInputAssemblyState(VkPipelineInputAssemblyStateCreateInfo.calloc(s).sType$Default()
                        .topology(topology))
                .pViewportState(VkPipelineViewportStateCreateInfo.calloc(s).sType$Default().viewportCount(1).scissorCount(1))
                .pRasterizationState(VkPipelineRasterizationStateCreateInfo.calloc(s).sType$Default().lineWidth(1)
                        .cullMode(cull).frontFace(front))
                .pMultisampleState(VkPipelineMultisampleStateCreateInfo.calloc(s).sType$Default()
                        .rasterizationSamples(VK_SAMPLE_COUNT_1_BIT))
                .pDepthStencilState(VkPipelineDepthStencilStateCreateInfo.calloc(s).sType$Default()
                        .depthTestEnable(depth).depthWriteEnable(depth && state.depth.write).depthCompareOp(compare))
                .pColorBlendState(VkPipelineColorBlendStateCreateInfo.calloc(s).sType$Default().pAttachments(blend))
                .pDynamicState(VkPipelineDynamicStateCreateInfo.calloc(s).sType$Default()
                        .pDynamicStates(s.ints(VK_DYNAMIC_STATE_VIEWPORT,VK_DYNAMIC_STATE_SCISSOR)));
        check(vkCreateGraphicsPipelines(device,VK_NULL_HANDLE,graphics,null,handle),"graph graphics pipeline");
        return handle.get(0);
    }

    private static void sync(VkCommandBuffer cmd,MemoryStack s) {
        int stages=VK_PIPELINE_STAGE_TRANSFER_BIT|VK_PIPELINE_STAGE_VERTEX_INPUT_BIT|VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT|VK_PIPELINE_STAGE_VERTEX_SHADER_BIT|
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT|VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT|
                VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT|VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
        int writes=VK_ACCESS_TRANSFER_WRITE_BIT|VK_ACCESS_SHADER_WRITE_BIT|VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT|
                VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
        var edge=VkMemoryBarrier.calloc(1,s).sType$Default().srcAccessMask(writes)
                .dstAccessMask(writes|VK_ACCESS_VERTEX_ATTRIBUTE_READ_BIT|VK_ACCESS_SHADER_READ_BIT|VK_ACCESS_COLOR_ATTACHMENT_READ_BIT|
                        VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT);
        vkCmdPipelineBarrier(cmd,stages,stages,0,edge,null,null);
    }

    public void record(VkCommandBuffer cmd,MemoryStack s,GraphPlan.Operation op,PackResources resources) {
        var rect=VkRect2D.calloc(1,s);
        var colors=VkRenderingAttachmentInfo.calloc(state.colors.length,s);
        var info=VkRenderingInfo.calloc(s).sType$Default().layerCount(1);
        for (int i=0;i<targets.length;i++) {
            var t=resources.target(targets[i].binding);
            if (i==0) rect.extent().set(t.plan.w,t.plan.h);
            if (t.plan.w<=0 || t.plan.w!=rect.extent().width() || t.plan.h!=rect.extent().height())
                throw new IllegalArgumentException("Missing or mismatched attachment in "+op.pass);
            boolean depth=i==state.colors.length;
            var attachment=depth?VkRenderingAttachmentInfo.calloc(s):colors.get(i);
            var load=depth?state.depth.load:state.colors[i].load;
            int loadOp=switch(load) {
                case clear -> VK_ATTACHMENT_LOAD_OP_CLEAR;
                case load -> VK_ATTACHMENT_LOAD_OP_LOAD;
                case discard -> VK_ATTACHMENT_LOAD_OP_DONT_CARE;
            };
            attachment.sType$Default().imageView(t.frames[t.current].view()).imageLayout(VK_IMAGE_LAYOUT_GENERAL)
                    .loadOp(loadOp).storeOp(VK_ATTACHMENT_STORE_OP_STORE);
            if (depth) {
                attachment.clearValue().depthStencil().depth(state.depth.clear);
                info.pDepthAttachment(attachment);
            } else {
                var clear=attachment.clearValue().color();
                for (int k=0;k<4;k++) {
                    double value=state.colors[i].clear[k];
                    if (targets[i].format.integer) clear.uint32(k,(int)(long)value);
                    else clear.float32(k,(float)value);
                }
            }
        }
        if (colors.hasRemaining()) info.pColorAttachments(colors);
        sync(cmd,s);
        boolean hasVertices=op.count(0)>0 && op.count(1)>0;
        if (hasVertices && streamSlots.length>0) {
            var buffers=s.mallocLong(streamSlots.length);
            var offsets=s.mallocLong(streamSlots.length);
            for (int i=0;i<streamSlots.length;i++) {
                var stream=state.streams[i];
                int count=op.count(stream.rate()==GraphicsState.Rate.vertex?0:1);
                long end=stream.offset()+(long)count*stream.stride();
                buffers.put(i,resources.buffers.vertex(streamSlots[i],end));
                offsets.put(i,stream.offset());
            }
            vkCmdBindVertexBuffers(cmd,0,buffers,offsets);
        }
        vkCmdBeginRenderingKHR(cmd,info.renderArea(rect.get(0)));
        vkCmdSetViewport(cmd,0,VkViewport.calloc(1,s).width(rect.extent().width()).height(rect.extent().height()).maxDepth(1));
        vkCmdSetScissor(cmd,0,rect);
        if (hasVertices) vkCmdDraw(cmd,op.count(0),op.count(1),0,0);
        vkCmdEndRenderingKHR(cmd);
        sync(cmd,s);
    }
}
