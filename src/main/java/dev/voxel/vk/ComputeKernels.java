package dev.voxel.vk;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.spvc.SpvcReflectedResource;
import org.lwjgl.vulkan.*;

import static dev.voxel.vk.VulkanChecks.check;
import static org.lwjgl.util.spvc.Spv.SpvDecorationBinding;
import static org.lwjgl.util.spvc.Spv.SpvDecorationDescriptorSet;
import static org.lwjgl.util.spvc.Spvc.*;
import static org.lwjgl.vulkan.KHRPushDescriptor.*;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR;
import static org.lwjgl.vulkan.VK12.*;

/**
 * Keep the shader binding numbers stable across passes. SPIRV-Cross enumerates
 * only the bindings that survived optimization so a pass can use a small push
 * descriptor set even when the complete frame has many more resources.
 */
final class ComputeKernels {
    private record Binding(int index, int type) {}

    private final VkDevice device;
    private final long[] sets, layouts, pipelines;
    private final Binding[][] resources;
    private final String[] sources;
    private final PackSpec spec;

    ComputeKernels(PackSpec spec,DeviceProfile profile, Path directory, ComputeKernels previous,
                   boolean matrix, java.util.function.Consumer<String> stage) throws IOException {
        this.spec=spec;
        this.device=profile.backend.vkDevice();
        int count=spec.steps.length;
        sets=new long[count];
        layouts=new long[count];
        pipelines=new long[count];
        resources=new Binding[count][];
        sources=new String[count];
        var shaders = new ShaderSources(spec,directory);
        try (var compiler=new ShaderCompiler()) {
            var cache=new KernelCache(spec,compiler);
            for (Pass pass:spec.steps) {
                if (!pass.shouldCompile(matrix, profile.rays(), profile.reconstruction())) continue;
                int i = pass.ordinal();
                stage.accept(pass.name);
                String source=sources[i]=shaders.compute(pass);
                if (previous!=null && source.equals(previous.sources[i])) continue;
                byte[] code=cache.compute(pass,source);
                try {
                    createPipeline(pass, code, profile.pushDescriptors);
                } catch (RuntimeException e) {
                    if (pass.requires!=Pass.Feature.rays || e instanceof IllegalArgumentException) throw e;
                    profile.disableRays(e);
                }
            }
            dev.voxel.KavoraVoxel.LOG.info("Reused {} compiled kernels for {}",cache.hits(),spec.id);
        } catch (IOException | RuntimeException | Error e) {
            destroy();
            throw e;
        }
        // Move ownership only after every changed pass has succeeded. The
        // encoder retires the replaced objects once in-flight commands finish.
        if (previous != null) {
            for (int i = 0; i < pipelines.length; i++) {
                if (pipelines[i] != 0 || previous.pipelines[i]==0) continue;
                pipelines[i] = previous.pipelines[i];
                layouts[i] = previous.layouts[i];
                sets[i] = previous.sets[i];
                resources[i] = previous.resources[i];
                previous.pipelines[i] = previous.layouts[i] = previous.sets[i] = 0;
            }
        }
    }

    private static int descriptor(PackSpec.Port port) {
        return switch(port) {
            case sampler -> VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
            case storage -> VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
            case uniform -> VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
            case buffer -> VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
            case acceleration -> VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR;
        };
    }

    private void createPipeline(Pass pass, byte[] data, int maxPush) {
        int i = pass.ordinal();
        ByteBuffer code = MemoryUtil.memAlloc(data.length).put(data).flip();
        long module = 0;
        try (MemoryStack s = MemoryStack.stackPush()) {
            ByteBuffer entry = s.UTF8("main");
            var result = s.mallocLong(1);
            var shader = VkShaderModuleCreateInfo.calloc(s).sType$Default().pCode(code);
            check(vkCreateShaderModule(device, shader, null, result), pass + " module");
            module = result.get(0);
            resources[i] = reflect(s, code);
            if (resources[i].length > maxPush)
                throw new IllegalStateException(pass + " needs " + resources[i].length +
                        " push descriptors, device supports " + maxPush);
            var bindings = VkDescriptorSetLayoutBinding.calloc(resources[i].length, s);
            for (int j = 0; j < resources[i].length; ++j) {
                Binding b = resources[i][j];
                var expected=spec.port(b.index);
                if (expected==null || descriptor(expected)!=b.type)
                    throw new IllegalArgumentException(pass+" has incompatible binding "+b.index+", declared "+expected);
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
            MemoryUtil.memFree(code);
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
                    SPVC_RESOURCE_TYPE_SAMPLED_IMAGE, SPVC_RESOURCE_TYPE_STORAGE_IMAGE, SPVC_RESOURCE_TYPE_ACCELERATION_STRUCTURE}) {
                int vkType = switch (type) {
                    case SPVC_RESOURCE_TYPE_UNIFORM_BUFFER -> VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
                    case SPVC_RESOURCE_TYPE_STORAGE_BUFFER -> VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
                    case SPVC_RESOURCE_TYPE_ACCELERATION_STRUCTURE -> VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR;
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

    VkWriteDescriptorSet.Buffer descriptors(MemoryStack stack) {
        var sets = VkWriteDescriptorSet.calloc(spec.bindings, stack);
        spec.eachBinding((binding,i) -> sets.get(i).sType$Default().dstBinding(binding).descriptorCount(1));
        return sets;
    }

    void run(VkCommandBuffer cmd, GraphPlan.Operation op, VkWriteDescriptorSet.Buffer frame) {
        var pass=op.pass;
        if (pipelines[pass.index]==0) throw new IllegalStateException("Unsupported pass " + pass);
        int i = pass.ordinal();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var writes = VkWriteDescriptorSet.malloc(resources[i].length, stack);
            for (int j = 0; j < resources[i].length; ++j) {
                Binding b = resources[i][j];
                var src = frame.get(spec.slot(b.index));
                if (src.descriptorType() != b.type) throw new IllegalStateException(pass + " incorrect binding " + b.index);
                writes.get(j).set(src);
            }
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipelines[i]);
            vkCmdPushDescriptorSetKHR(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, layouts[i], 0, writes);
            vkCmdDispatch(cmd, op.groups(0), op.groups(1), op.groups(2));
        }
    }

    void destroy() {
        for (int i = 0; i < pipelines.length; i++) {
            vkDestroyPipeline(device, pipelines[i], null);
            vkDestroyPipelineLayout(device, layouts[i], null);
            vkDestroyDescriptorSetLayout(device, sets[i], null);
        }
    }
}
