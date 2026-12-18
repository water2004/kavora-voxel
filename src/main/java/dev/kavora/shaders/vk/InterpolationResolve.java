package dev.kavora.shaders.vk;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import static dev.kavora.shaders.vk.VulkanChecks.check;
import static org.lwjgl.vulkan.KHRPushDescriptor.*;
import static org.lwjgl.vulkan.VK12.*;

/** Presentation-only inputs, independent of the world's shading graph.
 * Compiled alongside the optional interpolation session on its worker. */
public final class InterpolationResolve implements AutoCloseable {
    private static final int[] TYPES = {
            VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
            VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE, VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE };
    private final VkDevice device;
    private long pipeline, layout, set, sampler;

    public InterpolationResolve(VkDevice device) throws IOException {
        this.device = device;
        long module = 0;
        ByteBuffer code = null;
        String file = "/voxel/interpolate.comp";
        try (var input = InterpolationResolve.class.getResourceAsStream(file);
             var compiler = new ShaderCompiler(); var s = MemoryStack.stackPush()) {
            if (input == null) throw new IOException("Missing " + file);
            var data = compiler.compile(file,new String(input.readAllBytes(),StandardCharsets.UTF_8),
                    org.lwjgl.util.shaderc.Shaderc.shaderc_compute_shader);
            code = MemoryUtil.memAlloc(data.length).put(data).flip();
            var id = s.mallocLong(1);
            check(vkCreateShaderModule(device,VkShaderModuleCreateInfo.calloc(s).sType$Default().pCode(code),null,id),file);
            module = id.get(0);
            var bindings = VkDescriptorSetLayoutBinding.calloc(TYPES.length,s);
            for (int i=0;i<TYPES.length;i++) bindings.get(i).binding(i).descriptorCount(1)
                    .descriptorType(TYPES[i]).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            var desc = VkDescriptorSetLayoutCreateInfo.calloc(s).sType$Default()
                    .flags(VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR).pBindings(bindings);
            check(vkCreateDescriptorSetLayout(device,desc,null,id),"interpolation descriptors");
            set = id.get(0);
            var info = VkPipelineLayoutCreateInfo.calloc(s).sType$Default().pSetLayouts(s.longs(set));
            check(vkCreatePipelineLayout(device,info,null,id),"interpolation layout");
            layout = id.get(0);
            var pc = VkComputePipelineCreateInfo.calloc(1,s).sType$Default().layout(layout);
            pc.stage().sType$Default().stage(VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(s.UTF8("main"));
            check(vkCreateComputePipelines(device,0,pc,null,id),"interpolation resolve");
            pipeline = id.get(0);
            var linear = VkSamplerCreateInfo.calloc(s).sType$Default().magFilter(VK_FILTER_LINEAR).minFilter(VK_FILTER_LINEAR)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE).addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE);
            check(vkCreateSampler(device,linear,null,id),"interpolation sampler");
            sampler = id.get(0);
        } catch (IOException | RuntimeException | Error failure) {
            close();
            throw failure;
        } finally {
            if (module != 0) vkDestroyShaderModule(device,module,null);
            if (code != null) MemoryUtil.memFree(code);
        }
    }

    public void apply(VkCommandBuffer cmd, int w, int h,
                      long current, long previous, long motion, long generated, long result) {
        try (var s = MemoryStack.stackPush()) {
            var views = s.longs(current,previous,motion,generated,result);
            var writes = VkWriteDescriptorSet.calloc(TYPES.length,s);
            for (int i=0;i<TYPES.length;i++) {
                var image = VkDescriptorImageInfo.calloc(1,s).imageView(views.get(i)).imageLayout(VK_IMAGE_LAYOUT_GENERAL)
                        .sampler(TYPES[i]==VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER ? sampler : 0);
                writes.get(i).sType$Default().dstBinding(i).descriptorType(TYPES[i]).descriptorCount(1).pImageInfo(image);
            }
            vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,pipeline);
            vkCmdPushDescriptorSetKHR(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,layout,0,writes);
            vkCmdDispatch(cmd,Math.ceilDiv(w,8),Math.ceilDiv(h,8),1);
        }
    }

    @Override public void close() {
        vkDestroySampler(device,sampler,null);
        vkDestroyPipeline(device,pipeline,null);
        vkDestroyPipelineLayout(device,layout,null);
        vkDestroyDescriptorSetLayout(device,set,null);
    }
}
