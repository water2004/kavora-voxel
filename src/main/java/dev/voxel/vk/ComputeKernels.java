package dev.voxel.vk;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.spvc.SpvcReflectedResource;
import org.lwjgl.vulkan.*;

import static org.lwjgl.util.shaderc.Shaderc.*;
import static org.lwjgl.util.spvc.Spv.SpvDecorationBinding;
import static org.lwjgl.util.spvc.Spv.SpvDecorationDescriptorSet;
import static org.lwjgl.util.spvc.Spvc.*;
import static org.lwjgl.vulkan.KHRPushDescriptor.*;
import static org.lwjgl.vulkan.VK12.*;

/**
 * Keep the shader binding numbers stable across passes. SPIRV-Cross enumerates
 * only the bindings that survived optimization so a pass can use a small push
 * descriptor set even when the complete frame has many more resources.
 */
final class ComputeKernels {
    private record Binding(int index, int type) {}

    private final VkDevice device;
    private final long[] sets = new long[Pass.ORDER.length];
    private final long[] layouts = new long[Pass.ORDER.length];
    private final long[] pipelines = new long[Pass.ORDER.length];
    private final Binding[][] resources = new Binding[Pass.ORDER.length][];
    private int slots;

    ComputeKernels(VkDevice device, Path shaderDirectory) throws IOException {
        this.device = device;
        long compiler = shaderc_compiler_initialize();
        long options = shaderc_compile_options_initialize();
        try {
            if (compiler == 0 || options == 0) throw new IllegalStateException("Failed to start shaderc");
            shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_2);
            shaderc_compile_options_set_optimization_level(options, shaderc_optimization_level_performance);
            for (Pass pass : Pass.ORDER) {
                createPipeline(compiler, options, pass, pass.load(shaderDirectory));
            }
        } catch (IOException | RuntimeException | Error e) {
            destroy();
            throw e;
        } finally {
            if (options != 0) shaderc_compile_options_release(options);
            if (compiler != 0) shaderc_compiler_release(compiler);
        }
    }

    private void createPipeline(long compiler, long options, Pass pass, String source) {
        int i = pass.ordinal();
        ByteBuffer glsl = MemoryUtil.memUTF8(source, false);
        long spv = 0;
        long module = 0;
        try (MemoryStack s = MemoryStack.stackPush()) {
            ByteBuffer entry = s.UTF8("main");
            spv = shaderc_compile_into_spv(compiler, glsl, shaderc_compute_shader, s.UTF8(pass.name + ".comp"), entry, options);
            if (spv == 0) throw new IllegalStateException("shaderc returned null for " + pass);
            if (shaderc_result_get_compilation_status(spv) != shaderc_compilation_status_success) {
                throw new IllegalArgumentException(pass + " " + shaderc_result_get_error_message(spv));
            }
            var code = shaderc_result_get_bytes(spv);
            var result = s.mallocLong(1);
            var shader = VkShaderModuleCreateInfo.calloc(s).sType$Default().pCode(code);
            check(vkCreateShaderModule(device, shader, null, result), pass + " module");
            module = result.get(0);
            resources[i] = reflect(s, code);
            var bindings = VkDescriptorSetLayoutBinding.calloc(resources[i].length, s);
            for (int j = 0; j < resources[i].length; ++j) {
                Binding b = resources[i][j];
                slots = Math.max(slots, b.index + 1);
                bindings.get(j).binding(b.index).descriptorCount(1).descriptorType(b.type).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            }
            var set = VkDescriptorSetLayoutCreateInfo.calloc(s).sType$Default()
                    .flags(VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR).pBindings(bindings);
            check(vkCreateDescriptorSetLayout(device, set, null, result), pass + " descriptor layout");
            sets[i] = result.get(0);
            var layout = VkPipelineLayoutCreateInfo.calloc(s).sType$Default().pSetLayouts(s.longs(sets[i]));
            check(vkCreatePipelineLayout(device, layout, null, result), pass + " pipeline layout");
            layouts[i] = result.get(0);
            var pipeline = VkComputePipelineCreateInfo.calloc(1, s).sType$Default().layout(layouts[i]);
            pipeline.stage().sType$Default().stage(VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(entry);
            check(vkCreateComputePipelines(device, VK_NULL_HANDLE, pipeline, null, result), pass + " pipeline");
            pipelines[i] = result.get(0);
        } finally {
            if (module != 0) vkDestroyShaderModule(device, module, null);
            if (spv != 0) shaderc_result_release(spv);
            MemoryUtil.memFree(glsl);
        }
    }

    private static Binding[] reflect(MemoryStack s, ByteBuffer code) {
        var ptr = s.mallocPointer(1);
        var count = s.mallocPointer(1);
        reflectCheck(spvc_context_create(ptr));
        long context = ptr.get(0);
        try {
            var words = code.asIntBuffer();
            reflectCheck(spvc_context_parse_spirv(context, words, words.remaining(), ptr));
            reflectCheck(spvc_context_create_compiler(context, SPVC_BACKEND_NONE, ptr.get(0), SPVC_CAPTURE_MODE_TAKE_OWNERSHIP, ptr));
            long compiler = ptr.get(0);
            reflectCheck(spvc_compiler_create_shader_resources(compiler, ptr));
            long list = ptr.get(0);
            var out = new ArrayList<Binding>();
            for (int type : new int[]{SPVC_RESOURCE_TYPE_UNIFORM_BUFFER, SPVC_RESOURCE_TYPE_STORAGE_BUFFER,
                    SPVC_RESOURCE_TYPE_SAMPLED_IMAGE, SPVC_RESOURCE_TYPE_STORAGE_IMAGE}) {
                int vkType = switch (type) {
                    case SPVC_RESOURCE_TYPE_UNIFORM_BUFFER -> VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
                    case SPVC_RESOURCE_TYPE_STORAGE_BUFFER -> VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
                    case SPVC_RESOURCE_TYPE_SAMPLED_IMAGE -> VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
                    default -> VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
                };
                reflectCheck(spvc_resources_get_resource_list_for_type(list, type, ptr, count));
                if (count.get(0) == 0) continue;
                for (var item : SpvcReflectedResource.create(ptr.get(0), (int)count.get(0))) {
                    if (spvc_compiler_get_decoration(compiler, item.id(), SpvDecorationDescriptorSet) != 0)
                        throw new IllegalArgumentException("Only descriptor set 0 is supported");
                    out.add(new Binding(spvc_compiler_get_decoration(compiler, item.id(), SpvDecorationBinding), vkType));
                }
            }
            return out.toArray(Binding[]::new);
        } finally {
            spvc_context_destroy(context);
        }
    }

    private static void reflectCheck(int result) {
        if (result != SPVC_SUCCESS) throw new IllegalStateException("SPIRV-Cross reflection failed " + result);
    }

    VkWriteDescriptorSet.Buffer descriptors(MemoryStack stack, int supplied) {
        if (slots > supplied) throw new IllegalStateException("Missing frame binding " + (slots - 1));
        var sets = VkWriteDescriptorSet.calloc(supplied, stack);
        for (int i = 0; i < supplied; ++i) sets.get(i).sType$Default().dstBinding(i).descriptorCount(1);
        return sets;
    }

    void run(VkCommandBuffer cmd, Pass pass, VkWriteDescriptorSet.Buffer frame, int width, int height) {
        run(cmd, pass, frame, width, height, 1);
    }

    void run(VkCommandBuffer cmd, Pass pass, VkWriteDescriptorSet.Buffer frame, int width, int height, int depth) {
        int i = pass.ordinal();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var writes = VkWriteDescriptorSet.malloc(resources[i].length, stack);
            for (int j = 0; j < resources[i].length; ++j) {
                Binding b = resources[i][j];
                var src = frame.get(b.index);
                if (src.descriptorType() != b.type) throw new IllegalStateException(pass + " incorrect binding " + b.index);
                writes.get(j).set(src);
            }
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipelines[i]);
            vkCmdPushDescriptorSetKHR(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, layouts[i], 0, writes);
            vkCmdDispatch(cmd, (width + 7) / 8, (height + 7) / 8, depth);
        }
    }

    void destroy() {
        for (int i = 0; i < pipelines.length; i++) {
            vkDestroyPipeline(device, pipelines[i], null);
            vkDestroyPipelineLayout(device, layouts[i], null);
            vkDestroyDescriptorSetLayout(device, sets[i], null);
        }
    }

    static void check(int result, String operation) {
        if (result != VK_SUCCESS) throw new IllegalStateException("Vulkan " + operation + " failed, VkResult " + result);
    }
}
