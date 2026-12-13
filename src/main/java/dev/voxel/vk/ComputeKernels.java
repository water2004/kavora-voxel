package dev.voxel.vk;

import java.nio.ByteBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import static org.lwjgl.util.shaderc.Shaderc.*;
import static org.lwjgl.vulkan.KHRPushDescriptor.*;
import static org.lwjgl.vulkan.VK12.*;

/** The compute passes share a single push descriptor layout on RenderPearl's graphics queue. */
final class ComputeKernels {
    private static final int SAMPLED = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
    private static final int STORAGE = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
    private static final int[] TYPES = {
        SAMPLED, SAMPLED, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,
        SAMPLED, STORAGE, STORAGE, STORAGE, SAMPLED, SAMPLED, STORAGE, SAMPLED, SAMPLED,
        VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, SAMPLED, SAMPLED
    };
    private static final String[] NAMES = {"irradiance", "volume", "lighting", "resolve"};

    private final VkDevice device;
    private long setLayout;
    private long pipelineLayout;
    private final long[] pipelines = new long[NAMES.length];

    ComputeKernels(VkDevice device, String[] sources) {
        this.device = device;
        if (sources.length != NAMES.length) throw new IllegalArgumentException("Expected four compute shaders");
        try (MemoryStack s = MemoryStack.stackPush()) {
            var result = s.mallocLong(1);
            var bindings = VkDescriptorSetLayoutBinding.calloc(TYPES.length, s);
            for (int i = 0; i < TYPES.length; ++i) {
                bindings.get(i).binding(i).descriptorCount(1).descriptorType(TYPES[i]).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            }
            var layout = VkDescriptorSetLayoutCreateInfo.calloc(s).sType$Default()
                .flags(VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR).pBindings(bindings);
            check(vkCreateDescriptorSetLayout(device, layout, null, result), "descriptor layout");
            setLayout = result.get(0);
            var pipeline = VkPipelineLayoutCreateInfo.calloc(s).sType$Default().pSetLayouts(s.longs(setLayout));
            check(vkCreatePipelineLayout(device, pipeline, null, result), "pipeline layout");
            pipelineLayout = result.get(0);
            compile(sources);
        } catch (RuntimeException | Error e) {
            destroy();
            throw e;
        }
    }

    private void compile(String[] sources) {
        long compiler = shaderc_compiler_initialize();
        long options = shaderc_compile_options_initialize();
        try {
            if (compiler == 0 || options == 0) throw new IllegalStateException("Failed to start shaderc");
            shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_2);
            shaderc_compile_options_set_optimization_level(options, shaderc_optimization_level_performance);
            for (int i = 0; i < pipelines.length; ++i) {
                pipelines[i] = createPipeline(compiler, options, NAMES[i], sources[i]);
            }
        } finally {
            if (options != 0) shaderc_compile_options_release(options);
            if (compiler != 0) shaderc_compiler_release(compiler);
        }
    }

    private long createPipeline(long compiler, long options, String name, String source) {
        ByteBuffer glsl = MemoryUtil.memUTF8(source, false);
        long spv = 0;
        long module = 0;
        try (MemoryStack s = MemoryStack.stackPush()) {
            ByteBuffer entry = s.UTF8("main");
            spv = shaderc_compile_into_spv(compiler, glsl, shaderc_compute_shader, s.UTF8(name + ".comp"), entry, options);
            if (spv == 0) throw new IllegalStateException("shaderc returned null for " + name);
            if (shaderc_result_get_compilation_status(spv) != shaderc_compilation_status_success) {
                throw new IllegalArgumentException(shaderc_result_get_error_message(spv));
            }
            var result = s.mallocLong(1);
            var shader = VkShaderModuleCreateInfo.calloc(s).sType$Default().pCode(shaderc_result_get_bytes(spv));
            check(vkCreateShaderModule(device, shader, null, result), name + " module");
            module = result.get(0);
            var pipeline = VkComputePipelineCreateInfo.calloc(1, s).sType$Default().layout(pipelineLayout);
            pipeline.stage().sType$Default().stage(VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(entry);
            check(vkCreateComputePipelines(device, VK_NULL_HANDLE, pipeline, null, result), name + " pipeline");
            return result.get(0);
        } finally {
            if (module != 0) vkDestroyShaderModule(device, module, null);
            if (spv != 0) shaderc_result_release(spv);
            MemoryUtil.memFree(glsl);
        }
    }

    static VkWriteDescriptorSet.Buffer descriptors(MemoryStack stack) {
        var sets = VkWriteDescriptorSet.calloc(TYPES.length, stack);
        for (int i = 0; i < TYPES.length; ++i) {
            sets.get(i).sType$Default().dstBinding(i).descriptorType(TYPES[i]).descriptorCount(1);
        }
        return sets;
    }

    void bind(VkCommandBuffer cmd, VkWriteDescriptorSet.Buffer sets) {
        vkCmdPushDescriptorSetKHR(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipelineLayout, 0, sets);
    }

    void run(VkCommandBuffer cmd, int index, int width, int height) {
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipelines[index]);
        vkCmdDispatch(cmd, (width + 7) / 8, (height + 7) / 8, 1);
    }

    void destroy() {
        for (long pipeline : pipelines) vkDestroyPipeline(device, pipeline, null);
        vkDestroyPipelineLayout(device, pipelineLayout, null);
        vkDestroyDescriptorSetLayout(device, setLayout, null);
    }

    static void check(int result, String operation) {
        if (result != VK_SUCCESS) throw new IllegalStateException("Vulkan " + operation + " failed, VkResult " + result);
    }
}
