package dev.voxel.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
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
    private final DescriptorSets[] allocated;
    private final String[] sources;
    private final PackSpec spec;
    private final TextureDescriptors textures;
    private final boolean[] indexed;
    private boolean usesTextures;

    ComputeKernels(PackSpec spec,DeviceProfile profile, Path directory, ComputeKernels previous,
                   boolean matrix, java.util.function.Consumer<String> stage) throws IOException {
        this.spec=spec;
        this.device=profile.backend.vkDevice();
        int count=spec.steps.length;
        sets=new long[count];
        layouts=new long[count];
        pipelines=new long[count];
        resources=new Binding[count][];
        allocated=new DescriptorSets[count];
        sources=new String[count];
        int limit=profile.modelTextureLimit(spec);
        textures=limit>0?new TextureDescriptors(device,limit):null;
        if (spec.modelTextures.length!=0)
            dev.voxel.KavoraVoxel.LOG.info("Model texture table for {}: {} descriptors (device budget {})",
                    spec.id,textureLimit(),limit);
        indexed=new boolean[count];
        var shaders = new ShaderSources(spec,directory,textureLimit()>0);
        try (var compiler=new ShaderCompiler()) {
            var cache=new KernelCache(spec,compiler);
            for (Pass pass:spec.steps) {
                if (pass.shader==null || !profile.allows(pass.requires,matrix)) continue;
                int i = pass.ordinal();
                stage.accept(pass.name);
                String source=sources[i]=shaders.compute(pass);
                if (previous!=null && source.equals(previous.sources[i])) continue;
                byte[] code=cache.compute(pass,source);
                try {
                    createPipeline(pass, code, profile.pushDescriptors);
                } catch (RuntimeException e) {
                    if (!java.util.Arrays.asList(pass.requires).contains(DeviceProfile.RAY_QUERY) || e instanceof IllegalArgumentException) throw e;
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
                indexed[i]=previous.indexed[i];
                usesTextures|=indexed[i];
                allocated[i] = previous.allocated[i];
                previous.allocated[i] = null;
                previous.pipelines[i] = previous.layouts[i] = previous.sets[i] = 0;
            }
        }
    }

    int textureLimit() { return textures==null?0:textures.limit; }

    void textures(VulkanCommandEncoder encoder,java.util.List<TextureViewAndSampler> views,
                  GpuTextureView fallback,long nearest) {
        if (usesTextures) textures.update(encoder,views,fallback,nearest);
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
            resources[i] = reflect(s, code,i);
            boolean push = resources[i].length <= maxPush;
            if (!push) {
                allocated[i] = new DescriptorSets(resources[i]);
                dev.voxel.KavoraVoxel.LOG.info("{} uses allocated descriptor sets ({} bindings, push limit {})",
                        pass.name,resources[i].length,maxPush);
            }
            var bindings = VkDescriptorSetLayoutBinding.calloc(resources[i].length, s);
            for (int j = 0; j < resources[i].length; ++j) {
                Binding b = resources[i][j];
                var expected=spec.port(b.index);
                if (expected==null || descriptor(expected)!=b.type)
                    throw new IllegalArgumentException(pass+" has incompatible binding "+b.index+", declared "+expected);
                bindings.get(j).binding(b.index).descriptorCount(1).descriptorType(b.type).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            }
            var set = VkDescriptorSetLayoutCreateInfo.calloc(s).sType$Default()
                    .flags(push ? VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR : 0).pBindings(bindings);
            check(vkCreateDescriptorSetLayout(device, set, null, result), pass + " descriptor layout");
            sets[i] = result.get(0);
            var layoutsUsed=indexed[i]?s.longs(sets[i],textures.layout):s.longs(sets[i]);
            var layout = VkPipelineLayoutCreateInfo.calloc(s).sType$Default().pSetLayouts(layoutsUsed);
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

    private Binding[] reflect(MemoryStack s, ByteBuffer code,int pass) {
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
                    int set=spvc_compiler_get_decoration(compiler,item.id(),SpvDecorationDescriptorSet);
                    int binding=spvc_compiler_get_decoration(compiler,item.id(),SpvDecorationBinding);
                    if (set==0) out.add(new Binding(binding,vkType));
                    else if (set==1 && binding==0 && textureLimit()>0 && vkType==VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        indexed[pass]=usesTextures=true;
                    else throw new IllegalArgumentException("Unexpected descriptor set "+set+" binding "+binding);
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

    // Push limits are per device, independent of legal pipeline resources.
    // Borrow one ordinary set per in-flight invocation. Never update a set
    // until the command encoder has retired its previous submission.
    private final class DescriptorSets {
        private final Map<Integer,Integer> sizes = new HashMap<>();
        private final ArrayList<Long> pools = new ArrayList<>();
        private final Queue<Long> free = new ConcurrentLinkedQueue<>();

        DescriptorSets(Binding[] bindings) {
            for (var b:bindings) sizes.merge(b.type,1,Integer::sum);
        }

        long acquire(MemoryStack stack, long layout) {
            Long ready = free.poll();
            if (ready!=null) return ready;
            var counts = VkDescriptorPoolSize.calloc(sizes.size(),stack);
            sizes.forEach((type,count) -> counts.get().type(type).descriptorCount(count));
            counts.flip();
            var poolInfo = VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(1).pPoolSizes(counts);
            var out = stack.mallocLong(1);
            check(vkCreateDescriptorPool(device,poolInfo,null,out),"compute descriptor pool");
            long pool = out.get(0);
            pools.add(pool);
            var alloc = VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                    .descriptorPool(pool).pSetLayouts(stack.longs(layout));
            check(vkAllocateDescriptorSets(device,alloc,out),"compute descriptor set");
            return out.get(0);
        }

        void destroy() {
            for (long pool:pools) vkDestroyDescriptorPool(device,pool,null);
            pools.clear();
            free.clear();
        }
    }

    void run(VulkanCommandEncoder encoder,VkCommandBuffer cmd, GraphPlan.Operation op, VkWriteDescriptorSet.Buffer frame) {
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
            var pool = allocated[i];
            if (pool==null) {
                vkCmdPushDescriptorSetKHR(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,layouts[i],0,writes);
            } else {
                long set = pool.acquire(stack,sets[i]);
                for (int j=0;j<writes.remaining();j++) writes.get(j).dstSet(set);
                vkUpdateDescriptorSets(device,writes,null);
                vkCmdBindDescriptorSets(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,layouts[i],0,stack.longs(set),null);
                encoder.queueForDestroy(() -> pool.free.add(set));
            }
            if (indexed[i]) textures.bind(cmd,stack,layouts[i]);
            vkCmdDispatch(cmd, op.groups(0), op.groups(1), op.groups(2));
        }
    }

    void destroy() {
        for (int i = 0; i < pipelines.length; i++) {
            if (allocated[i]!=null) allocated[i].destroy();
            vkDestroyPipeline(device, pipelines[i], null);
            vkDestroyPipelineLayout(device, layouts[i], null);
            vkDestroyDescriptorSetLayout(device, sets[i], null);
        }
        if (textures!=null) textures.destroy();
    }
}
