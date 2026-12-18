package dev.kavora.shaders.vk;

import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import static dev.kavora.shaders.vk.VulkanChecks.check;
import static org.lwjgl.vulkan.VK12.*;

/** Set one is a variable-size array of the game's actual view/sampler pairs.
 * Each in-flight submission owns a set. Texture storage stays with the game. */
final class TextureDescriptors {
    private final VkDevice device;
    final long layout;
    final int limit;
    private final ConcurrentLinkedQueue<Page> free=new ConcurrentLinkedQueue<>();
    private final List<Page> pages=new ArrayList<>();
    private long current;

    TextureDescriptors(VkDevice device,int available) {
        this.device=device;
        try (var s=MemoryStack.stackPush()) {
            var binding=VkDescriptorSetLayoutBinding.calloc(1,s).binding(0).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT | VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT);
            var flags=VkDescriptorSetLayoutBindingFlagsCreateInfo.calloc(s).sType$Default()
                    .pBindingFlags(s.ints(VK_DESCRIPTOR_BINDING_VARIABLE_DESCRIPTOR_COUNT_BIT));
            var info=VkDescriptorSetLayoutCreateInfo.calloc(s).sType$Default().pNext(flags.address()).pBindings(binding);
            var variable=VkDescriptorSetVariableDescriptorCountLayoutSupport.calloc(s).sType$Default();
            var support=VkDescriptorSetLayoutSupport.calloc(s).sType$Default().pNext(variable.address());
            vkGetDescriptorSetLayoutSupport(device,info,support);
            limit=support.supported()?(int)Math.min(available,Integer.toUnsignedLong(variable.maxVariableDescriptorCount())):0;
            if (limit==0) {
                layout=0;
                return;
            }
            binding.descriptorCount(limit);
            var out=s.mallocLong(1);
            check(vkCreateDescriptorSetLayout(device,info,null,out),"model texture layout");
            layout=out.get(0);
        }
    }

    private final class Page {
        private long pool,set;
        private VkDescriptorImageInfo.Buffer images;

        void reserve(MemoryStack s,int size) {
            if (images!=null && images.capacity()>=size) return;
            close();
            int count=(int)Math.min(limit,Long.highestOneBit(2L*size-1));
            var capacity=VkDescriptorPoolSize.calloc(1,s).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(count);
            var info=VkDescriptorPoolCreateInfo.calloc(s).sType$Default().maxSets(1).pPoolSizes(capacity);
            var out=s.mallocLong(1);
            check(vkCreateDescriptorPool(device,info,null,out),"model texture pool");
            pool=out.get(0);
            var variable=VkDescriptorSetVariableDescriptorCountAllocateInfo.calloc(s).sType$Default().pDescriptorCounts(s.ints(count));
            var alloc=VkDescriptorSetAllocateInfo.calloc(s).sType$Default().descriptorPool(pool)
                    .pNext(variable.address()).pSetLayouts(s.longs(layout));
            check(vkAllocateDescriptorSets(device,alloc,out),"model texture set");
            set=out.get(0);
            images=VkDescriptorImageInfo.calloc(count);
        }

        void close() {
            if (images!=null) images.free();
            images=null;
            vkDestroyDescriptorPool(device,pool,null);
            pool=0;
        }
    }

    void update(VulkanCommandEncoder encoder,List<TextureViewAndSampler> views,GpuTextureView fallback,long nearest) {
        var available=free.poll();
        var page=available==null?new Page():available;
        if (available==null) pages.add(page);
        try (var s=MemoryStack.stackPush()) {
            page.reserve(s,Math.max(1,views.size()));
            for (int i=0;i<page.images.capacity();i++) {
                var t=i<views.size()?views.get(i):null;
                boolean valid=t!=null && !t.view().isClosed() && !t.view().texture().isClosed() && !t.sampler().isClosed();
                var view=(VulkanGpuTextureView)(valid?t.view():fallback);
                long sampler=valid?((VulkanGpuSampler)t.sampler()).vkSampler():nearest;
                page.images.get(i).imageLayout(VK_IMAGE_LAYOUT_GENERAL).imageView(view.vkImageView()).sampler(sampler);
            }
            var write=VkWriteDescriptorSet.calloc(1,s).sType$Default().dstSet(page.set).dstBinding(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(page.images.capacity()).pImageInfo(page.images);
            vkUpdateDescriptorSets(device,write,null);
            current=page.set;
            encoder.queueForDestroy(()->free.add(page));
        }
    }

    void bind(VkCommandBuffer cmd,MemoryStack s,long pipelineLayout,int point) {
        vkCmdBindDescriptorSets(cmd,point,pipelineLayout,1,s.longs(current),null);
    }

    void destroy() {
        for (var page:pages) page.close();
        vkDestroyDescriptorSetLayout(device,layout,null);
    }
}
