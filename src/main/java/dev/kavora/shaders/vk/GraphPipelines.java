package dev.kavora.shaders.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import dev.kavora.shaders.vk.ProgramBindings.Binding;
import java.util.HashMap;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import static dev.kavora.shaders.vk.VulkanChecks.check;
import static org.lwjgl.vulkan.KHRPushDescriptor.*;
import static org.lwjgl.vulkan.VK12.*;

/**
 * Keep the shader binding numbers stable across passes. SPIRV-Cross enumerates
 * only the bindings that survived optimization so a pass can use a small push
 * descriptor set even when the complete frame has many more resources.
 */
final class GraphPipelines {

    private final VkDevice device;
    private final long[] sets, layouts, pipelines;
    private final Binding[][] resources;
    private final DescriptorSets[] allocated;
    private final ShaderSources.Source[][] sources;
    private final PipelineCommand[] commands;
    private final int[] stageMasks;
    private final PackSpec spec;
    private final TextureDescriptors textures;
    private final boolean[] indexed;
    private boolean usesTextures;

    GraphPipelines(PackSpec spec,DeviceProfile profile, Path directory, GraphPipelines previous,
                   boolean matrix, java.util.function.Consumer<String> stage) throws IOException {
        this.spec=spec;
        this.device=profile.backend.vkDevice();
        if ((long)Math.max(spec.params.parameters.length,spec.params.sceneParameters.length)*Float.BYTES>profile.uniformRange)
            throw new IllegalArgumentException("Pack parameters exceed maxUniformBufferRange "+profile.uniformRange);
        int count=spec.steps.length;
        sets=new long[count];
        layouts=new long[count];
        pipelines=new long[count];
        resources=new Binding[count][];
        allocated=new DescriptorSets[count];
        sources=new ShaderSources.Source[count][];
        commands=new PipelineCommand[count];
        stageMasks=new int[count];
        int limit=profile.modelTextureLimit(spec);
        textures=limit>0?new TextureDescriptors(device,limit):null;
        if (spec.modelTextures.length!=0)
            dev.kavora.shaders.KavoraShaders.LOG.info("Model texture table for {}: {} descriptors (device budget {})",
                    spec.id,textureLimit(),limit);
        indexed=new boolean[count];
        var shaders = new ShaderSources(spec,directory,textureLimit()>0);
        try (var compiler=new ShaderCompiler()) {
            var cache=new KernelCache(spec,compiler);
            for (Pass pass:spec.steps) {
                if (pass.program==null || !profile.allows(pass.requires,matrix)) continue;
                int i=pass.ordinal();
                if (pass.push.length>profile.maxPushBytes/4)
                    throw new IllegalArgumentException(pass+" exceeds maxPushConstantsSize "+profile.maxPushBytes);
                stage.accept(pass.name);
                commands[i]=PipelineCommand.link(pass.program,spec,profile);
                sources[i]=shaders.program(pass);
                if (previous!=null && java.util.Arrays.equals(sources[i],previous.sources[i])) continue;
                try {
                    createPipeline(pass,cache,profile.pushDescriptors);
                } catch (RuntimeException e) {
                    if (!java.util.Arrays.asList(pass.requires).contains(DeviceProfile.RAY_QUERY) || e instanceof IllegalArgumentException) throw e;
                    profile.disableRays(e);
                }
            }
            dev.kavora.shaders.KavoraShaders.LOG.info("Reused {} compiled kernels for {}",cache.hits(),spec.id);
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
                stageMasks[i]=previous.stageMasks[i];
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

    private long module(Pass pass,byte[] data,int stage,ProgramBindings used) {
        var code=MemoryUtil.memAlloc(data.length).put(data).flip();
        try (var s=MemoryStack.stackPush()) {
            used.read(code,stage);
            var result=s.mallocLong(1);
            var shader=VkShaderModuleCreateInfo.calloc(s).sType$Default().pCode(code);
            check(vkCreateShaderModule(device,shader,null,result),pass+" module");
            return result.get(0);
        } finally {
            MemoryUtil.memFree(code);
        }
    }

    private void createPipeline(Pass pass,KernelCache cache,int maxPush) {
        int i=pass.ordinal();
        var modules=new long[sources[i].length];
        try (MemoryStack s=MemoryStack.stackPush()) {
            var result=s.mallocLong(1);
            var used=new ProgramBindings(spec,pass,textureLimit()>0);
            var stages=VkPipelineShaderStageCreateInfo.calloc(modules.length,s);
            var entry=s.UTF8("main");
            for (int n=0;n<modules.length;n++) {
                var source=sources[i][n];
                int flag=switch(source.stage()) {
                    case compute -> VK_SHADER_STAGE_COMPUTE_BIT;
                    case vertex -> VK_SHADER_STAGE_VERTEX_BIT;
                    case fragment -> VK_SHADER_STAGE_FRAGMENT_BIT;
                };
                modules[n]=module(pass,cache.compile(pass,source),flag,used);
                stages.get(n).sType$Default().stage(flag).module(modules[n]).pName(entry);
                stageMasks[i]|=flag;
            }
            indexed[i]=used.indexed;
            usesTextures|=indexed[i];
            resources[i]=used.finish();
            boolean push = resources[i].length <= maxPush;
            if (!push) {
                allocated[i] = new DescriptorSets(resources[i]);
                dev.kavora.shaders.KavoraShaders.LOG.info("{} uses allocated descriptor sets ({} bindings, push limit {})",
                        pass.name,resources[i].length,maxPush);
            }
            var bindings = VkDescriptorSetLayoutBinding.calloc(resources[i].length, s);
            for (int j = 0; j < resources[i].length; ++j) {
                Binding b = resources[i][j];
                bindings.get(j).binding(b.index()).descriptorCount(1).descriptorType(b.type()).stageFlags(b.stages());
            }
            var set = VkDescriptorSetLayoutCreateInfo.calloc(s).sType$Default()
                    .flags(push ? VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR : 0).pBindings(bindings);
            check(vkCreateDescriptorSetLayout(device, set, null, result), pass + " descriptor layout");
            sets[i] = result.get(0);
            var layoutsUsed=indexed[i]?s.longs(sets[i],textures.layout):s.longs(sets[i]);
            var layout = VkPipelineLayoutCreateInfo.calloc(s).sType$Default().pSetLayouts(layoutsUsed);
            if (pass.push.length!=0) layout.pPushConstantRanges(VkPushConstantRange.calloc(1,s)
                    .stageFlags(stageMasks[i]).size(4*pass.push.length));
            check(vkCreatePipelineLayout(device, layout, null, result), pass + " pipeline layout");
            layouts[i] = result.get(0);
            pipelines[i]=commands[i].create(device,s,layouts[i],stages);
        } finally {
            for (long module:modules) if (module!=0) vkDestroyShaderModule(device,module,null);
        }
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
            for (var b:bindings) sizes.merge(b.type(),1,Integer::sum);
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

    void run(VulkanCommandEncoder encoder,VkCommandBuffer cmd, GraphPlan.Operation op,
             VkWriteDescriptorSet.Buffer frame,PackResources targets) {
        var pass=op.pass;
        if (pipelines[pass.index]==0) throw new IllegalStateException("Unsupported pass " + pass);
        int i = pass.ordinal();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var writes = VkWriteDescriptorSet.malloc(resources[i].length, stack);
            for (int j = 0; j < resources[i].length; ++j) {
                Binding b = resources[i][j];
                var src = frame.get(spec.slot(b.index()));
                if (src.descriptorType() != b.type())
                    throw new IllegalStateException(pass+" requires unavailable binding "+b.index()+" "+spec.source(b.index()));
                writes.get(j).set(src);
            }
            int point=commands[i].point();
            vkCmdBindPipeline(cmd,point,pipelines[i]);
            var pool = allocated[i];
            if (pool==null) {
                if (writes.hasRemaining()) vkCmdPushDescriptorSetKHR(cmd,point,layouts[i],0,writes);
            } else {
                long set = pool.acquire(stack,sets[i]);
                for (int j=0;j<writes.remaining();j++) writes.get(j).dstSet(set);
                vkUpdateDescriptorSets(device,writes,null);
                vkCmdBindDescriptorSets(cmd,point,layouts[i],0,stack.longs(set),null);
                encoder.queueForDestroy(() -> pool.free.add(set));
            }
            if (indexed[i]) textures.bind(cmd,stack,layouts[i],point);
            if (pass.push.length!=0) {
                var constants=stack.malloc(4*pass.push.length);
                op.push(constants);
                vkCmdPushConstants(cmd,layouts[i],stageMasks[i],0,constants);
            }
            commands[i].record(cmd,stack,op,targets);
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
