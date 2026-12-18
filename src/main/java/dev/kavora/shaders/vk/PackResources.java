package dev.kavora.shaders.vk;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.backend.vulkan.*;
import dev.kavora.shaders.world.SceneStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.*;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import static dev.kavora.shaders.vk.VulkanChecks.check;
import static org.lwjgl.vulkan.VK12.*;

/** Immutable pack assets and viewport-dependent targets. Pairs swap only
 * after successful submission. All retirement uses the game device timeline. */
final class PackResources implements AutoCloseable {
    private record Texture(int slot,StorageImage image,long sampler) {}
    static final class Target {
        final GraphPlan.Target plan;
        final StorageImage[] frames;
        int current;
        boolean written;

        final boolean history,currentSampler;

        Target(GraphPlan.Target plan,SceneAccess access) {
            history=access.history(plan.image);
            currentSampler=access.current(plan.image);
            this.plan=plan;
            frames=new StorageImage[plan.publisher==null?1:2];
        }
    }
    final GraphBuffers buffers;
    private final ArrayList<Texture> textures=new ArrayList<>();
    private final ArrayList<Target> targets=new ArrayList<>();
    private final ArrayList<Target> sceneHistory=new ArrayList<>();
    private record Empty(PackSpec.Format format,boolean volume) {}
    private final Map<Empty,StorageImage> emptyImages=new HashMap<>();
    private record Access(int binding,Target target,GraphPlan.Operation producer,SceneSpec.OnSkip policy,StorageImage zero) {}
    private final Map<SceneSpec.Stage,List<Access>> access=new EnumMap<>(SceneSpec.Stage.class);
    private final Map<Integer,TextureViewAndSampler> sceneViews=new HashMap<>();
    private final Map<String,VulkanGpuSampler> samplers=new HashMap<>();
    private final GraphPlan plan;
    private final PackSpec spec;
    private final DeviceProfile profile;
    private final VulkanDevice device;
    private final VulkanCommandEncoder encoder;
    private StorageImage output,foreground;
    private long bytes;

    PackResources(GraphPlan plan,DeviceProfile profile,VulkanCommandEncoder encoder,Map<Input,SceneStream> streams) {
        buffers=new GraphBuffers(plan,profile,encoder,streams);
        this.plan=plan;
        spec=plan.spec;
        for (var planTarget:plan.targets) {
            var target=new Target(planTarget,plan.sceneAccess);
            targets.add(target);
            if (target.history) sceneHistory.add(target);
        }
        this.profile=profile;
        device=profile.backend;
        this.encoder=encoder;
    }

    // An explicitly optional view has a real, zero-initialized image of its
    // declared type. Never alias it to unrelated scene color or depth.
    StorageImage zero(PackSpec.Format format,boolean volume) {
        return emptyImages.computeIfAbsent(new Empty(format,volume),k->track(SharedTexture.create(device,1,1,1,1,1,
                format(format),VK_IMAGE_USAGE_TRANSFER_DST_BIT|VK_IMAGE_USAGE_SAMPLED_BIT,volume)));
    }

    void beforeDraw(SceneSpec.Stage stage) {
        for (var read:access.getOrDefault(stage,List.of())) {
            var t=read.target;
            var source=t.frames[t.current];
            if (!read.producer.executed) {
                if (read.policy==SceneSpec.OnSkip.zero) source=read.zero;
                else if (read.policy!=SceneSpec.OnSkip.retain || !t.written)
                    throw new IllegalStateException(stage+" requires "+read.producer.pass+" for binding "+read.binding);
            } else t.written=true;
            expose(read.binding,source,t.plan.image.sampler);
        }
    }

    long bytes() { return bytes+buffers.bytes(); }
    long output() { return output.image(); }
    long foreground() { return foreground==null?0:foreground.image(); }
    // Publish only after a successful submission. A skipped producer must
    // leave the previous image visible even when other histories advance.
    void publish() {
        buffers.publish();
        for (var t:targets) if (t.plan.w!=0 && t.plan.publisher!=null && plan.operations[t.plan.publisher.index].executed) {
            t.current^=1;
            t.plan.published=true;
        }
    }

    long sampler(String name) {
        return filter(name).vkSampler();
    }

    private VulkanGpuSampler filter(String name) {
        return samplers.computeIfAbsent(name, key -> {
            var clamp=AddressMode.CLAMP_TO_EDGE;
            var repeat=AddressMode.REPEAT;
            var linear=FilterMode.LINEAR;
            var nearest=FilterMode.NEAREST;
            return switch(key) {
                case "nearest" -> new VulkanGpuSampler(device,clamp,clamp,nearest,nearest,1,OptionalDouble.of(0));
                case "linear" -> new VulkanGpuSampler(device,clamp,clamp,linear,linear,1,OptionalDouble.of(0));
                case "mipmapped" -> new VulkanGpuSampler(device,clamp,clamp,linear,linear,1,OptionalDouble.empty());
                case "periodic" -> new VulkanGpuSampler(device,repeat,repeat,linear,linear,1,OptionalDouble.empty());
                case "longitude" -> new VulkanGpuSampler(device,repeat,clamp,linear,linear,1,OptionalDouble.empty());
                default -> throw new IllegalArgumentException("Unknown sampler " + key);
            };
        });
    }

    Target target(int id) {
        for (var target:targets) if (target.plan.image.binding==id) return target;
        throw new IllegalArgumentException("Missing image "+id);
    }

    void copy(VkCommandBuffer cmd,MemoryStack s,Pass.Copy copy) {
        var src=target(copy.source);
        var dst=target(copy.target);
        var size=src.plan;
        if (size.w<=0 || size.w!=dst.plan.w || size.h!=dst.plan.h || size.d!=dst.plan.d)
            throw new IllegalArgumentException("Missing or mismatched copy targets "+copy.source+" -> "+copy.target);
        int aspect=size.image.format.depth?VK_IMAGE_ASPECT_DEPTH_BIT:VK_IMAGE_ASPECT_COLOR_BIT;
        var region=VkImageCopy.calloc(1,s);
        region.srcSubresource().set(aspect,0,0,1);
        region.dstSubresource().set(aspect,0,0,1);
        region.extent().set(size.w,size.h,size.d);
        vkCmdCopyImage(cmd,src.frames[src.current].image(),VK_IMAGE_LAYOUT_GENERAL,
                dst.frames[dst.current].image(),VK_IMAGE_LAYOUT_GENERAL,region);
    }

    static int format(PackSpec.Format value) {
        return switch (value) {
            case r8 -> VK_FORMAT_R8_UNORM;
            case rg8 -> VK_FORMAT_R8G8_UNORM;
            case rgba8 -> VK_FORMAT_R8G8B8A8_UNORM;
            case rgba16 -> VK_FORMAT_R16G16B16A16_UNORM;
            case rg16 -> VK_FORMAT_R16G16_UNORM;
            case r32ui -> VK_FORMAT_R32_UINT;
            case rgba16ui -> VK_FORMAT_R16G16B16A16_UINT;
            case rgba32ui -> VK_FORMAT_R32G32B32A32_UINT;
            case depth32f -> VK_FORMAT_D32_SFLOAT;
            case r32f -> VK_FORMAT_R32_SFLOAT;
            case r16f -> VK_FORMAT_R16_SFLOAT;
            case rg16f -> VK_FORMAT_R16G16_SFLOAT;
            case rgba16f -> VK_FORMAT_R16G16B16A16_SFLOAT;
            case rgba32f -> VK_FORMAT_R32G32B32A32_SFLOAT;
            case depth16 -> VK_FORMAT_D16_UNORM;
            case rg32ui -> VK_FORMAT_R32G32_UINT;
        };
    }

    void initialize(boolean batch) throws IOException {
        if (spec.capture!=null) for (var stage:SceneSpec.Stage.values())
            for (var read:spec.capture.samplers(stage).values()) if (read.after()!=null) {
                int binding=read.binding();
                var target=targets.stream().filter(t->t.plan.image.sampled==binding || t.plan.image.binding==binding)
                        .findFirst().orElseThrow();
                var image=target.plan.image;
                var zero=read.onSkip()==SceneSpec.OnSkip.zero?zero(image.format,image.size.length==3):null;
                access.computeIfAbsent(stage,k->new ArrayList<>())
                        .add(new Access(binding,target,plan.operation(read.after()),read.onSkip(),zero));
            }
        if (spec.data.buffers.length==0 && spec.data.textures.length==0 && emptyImages.isEmpty()) return;
        try (var stack=MemoryStack.stackPush()) {
            var cmd=encoder.allocateAndBeginTransientCommandBuffer();
            emptyImages.forEach((k,image)->image.initialize(cmd,stack,true,
                    k.format.depth?VK_IMAGE_ASPECT_DEPTH_BIT:VK_IMAGE_ASPECT_COLOR_BIT));
            for (var b:spec.data.buffers) if (b.file()!=null) buffers.load(spec,b,cmd,stack);
            for(var t:spec.data.textures) {
                if (!profile.allows(t.requires(),batch)) continue;
                load(t,cmd,stack);
            }
            VulkanCommandEncoder.memoryBarrier(cmd,stack);
            check(vkEndCommandBuffer(cmd),"pack assets");
            encoder.execute(cmd);
        }
    }

    private void load(PackSpec.Texture t,VkCommandBuffer cmd,MemoryStack s) throws IOException {
        int[] dims=t.size();
        int w=dims[0],h=dims[1],d=dims.length>2?dims[2]:1;
        int layers=Math.max(1,t.layers()),levels=Math.max(1,t.levels());
        var format=PackSpec.Format.valueOf(t.format());
        if (format.depth) throw new IOException("Expected color texture data in "+t.file());
        int stride=format.bytes;
        if (w<1 || h<1 || d<1 || (dims.length==3 && layers>1) || levels>32-Integer.numberOfLeadingZeros(Math.max(w,Math.max(h,d))))
            throw new IOException("Invalid dimensions " + t.file());
        long filter=sampler(t.sampler());
        var image=StorageImage.sampled(device,w,h,d,layers,levels,format(format),plan.sceneAccess.asset(t.binding()),dims.length==3);
        if (image.shared()!=null) expose(t.binding(),image,t.sampler());
        textures.add(new Texture(spec.slot(t.binding()),image,filter));
        bytes+=image.allocatedBytes();
        image.initialize(cmd,s,false);
        var region=VkBufferImageCopy.calloc(1,s);
        var data=MemoryUtil.memAlloc(Math.toIntExact((long)stride*w*h*d));
        try (var in=Files.newByteChannel(spec.file(t.file()))) {
            for (int layer=0;layer<layers;layer++) for (int m=0;m<levels;m++) {
                int x=Math.max(w>>m,1),y=Math.max(h>>m,1),z=Math.max(d>>m,1);
                data.clear().limit(stride*x*y*z);
                while (data.hasRemaining()) if (in.read(data)<0) throw new IOException("Short texture " + t.file());
                var src=encoder.transientMemory().uploadStaging(data.flip(),Math.max(4,stride),GpuBuffer.USAGE_COPY_SRC);
                region.bufferOffset(src.offset());
                region.imageSubresource().set(VK_IMAGE_ASPECT_COLOR_BIT,m,layer,1);
                region.imageExtent().set(x,y,z);
                vkCmdCopyBufferToImage(cmd,((VulkanGpuBuffer)src.buffer()).vkBuffer(),image.image(),VK_IMAGE_LAYOUT_GENERAL,region);
            }
            if (in.position()!=in.size()) throw new IOException("Trailing texture data " + t.file());
        } finally { MemoryUtil.memFree(data); }
    }

    private void expose(int binding,StorageImage image,String sampler) {
        var existing=sceneViews.get(binding);
        if (existing==null || existing.view()!=image.shared())
            sceneViews.put(binding,new TextureViewAndSampler(image.shared(),filter(sampler)));
    }

    TextureViewAndSampler sceneView(int binding) {
        var view=sceneViews.get(binding);
        if (view==null || view.view().isClosed()) throw new IllegalStateException("Unavailable scene sampler "+binding);
        return view;
    }

    private void allocate(VkCommandBuffer cmd,Target t) {
        var size=t.plan;
        var def=size.image;
        release(t);
        t.written=t.plan.published=false;
        if (size.w==0) return;
        boolean visible=t.history || t.currentSampler;
        boolean copyOut=spec.data.presentation.display(def.binding);
        for (int i=0;i<t.frames.length;i++) {
            t.frames[i]=track(StorageImage.target(device,size.w,size.h,size.d,def,copyOut,visible));
            try (var init=MemoryStack.stackPush()) {
                t.frames[i].initialize(cmd,init,visible || t.frames.length==2,
                        def.format.depth?VK_IMAGE_ASPECT_DEPTH_BIT:VK_IMAGE_ASPECT_COLOR_BIT);
            }
        }
    }

    // Published histories are already readable by the first solid draw. At
    // resize or world replacement allocate cleared pairs before borrowing them.
    void beginScene(boolean reset) {
        VkCommandBuffer cmd=null;
        for (var t:sceneHistory) {
            var def=t.plan.image;
            if (t.plan.update(false) || reset) {
                if (cmd==null) cmd=encoder.allocateAndBeginTransientCommandBuffer();
                allocate(cmd,t);
                plan.operations[t.plan.publisher.index].invalidate();
            }
            expose(def.previous,t.frames[t.current^1],def.sampler);
        }
        if (cmd!=null) {
            try (var stack=MemoryStack.stackPush()) { VulkanCommandEncoder.memoryBarrier(cmd,stack); }
            check(vkEndCommandBuffer(cmd),"initialize scene history");
            encoder.execute(cmd);
        }
    }

    boolean resize(VkCommandBuffer cmd,boolean reconstruct,boolean discard) {
        boolean reset=output==null;
        for (var t:targets) {
            var size=t.plan;
            var def=size.image;
            if (discard) t.written=false;
            if (!t.history && (size.update(reconstruct) || discard && size.publisher!=null)) {
                if (size.publisher==null) reset=true;
                allocate(cmd,t);
            }
            if (spec.data.presentation.display(def.binding)) {
                if (size.w!=plan.vars.get("outW") || size.h!=plan.vars.get("outH") || size.d!=1 || t.frames.length!=1 ||
                        !(def.format==PackSpec.Format.r32ui || def.format==PackSpec.Format.rgba8))
                    throw new IllegalArgumentException("Output must be a display-sized r32ui or rgba8 image");
                if (def.binding==spec.data.presentation.color()) output=t.frames[0];
                else foreground=t.frames[0];
            }
        }
        if (output==null) throw new IllegalArgumentException("Pack did not allocate an output");
        return reset;
    }

    private StorageImage track(StorageImage image) {
        bytes+=image.allocatedBytes();
        return image;
    }

    void bind(MemoryStack s,VkWriteDescriptorSet.Buffer sets,long resolved) {
        buffers.bind(s,sets);
        for(var t:textures) image(s,sets.get(t.slot),t.image.view(),t.sampler);
        for(var t:targets) {
            if (t.plan.w==0) continue;
            var def=t.plan.image;
            long current=t.frames[t.current].view();
            if (def.port()!=null) image(s,sets.get(spec.slot(def.binding)),current,def.port()==PackSpec.Port.sampler?sampler(def.sampler):0);
            if (def.sampled>=0) image(s,sets.get(spec.slot(def.sampled)),current,sampler(def.sampler));
            if (def.previous>=0) image(s,sets.get(spec.slot(def.previous)),t.frames[t.current^1].view(),
                    def.historyPort()==PackSpec.Port.sampler?sampler(def.sampler):0);
        }
        if (resolved!=0) {
            var t=spec.data.image(spec.data.presentation.resolve().target());
            image(s,sets.get(spec.slot(t.sampled)),resolved,sampler(t.sampler));
        }
    }
    static void image(MemoryStack stack,VkWriteDescriptorSet set,long view,long sampler) {
        set.descriptorType(sampler==0?VK_DESCRIPTOR_TYPE_STORAGE_IMAGE:VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
        set.pImageInfo(VkDescriptorImageInfo.calloc(1,stack).imageView(view)
                .imageLayout(VK_IMAGE_LAYOUT_GENERAL).sampler(sampler));
    }
    static void buffer(MemoryStack stack,VkWriteDescriptorSet set,long buffer,long offset,long range) {
        set.descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(VkDescriptorBufferInfo.calloc(1,stack)
                .buffer(buffer).offset(offset).range(range));
    }

    private void retire(StorageImage image) {
        if (image==null) return;
        bytes-=image.allocatedBytes();
        if (image.shared()!=null) {
            image.shared().close();
            image.shared().texture().close();
        } else encoder.queueForDestroy(() -> image.destroy(device));
    }

    private void release(Target target) {
        for (var image:target.frames) retire(image);
        Arrays.fill(target.frames,null);
        target.current=0;
    }

    @Override public void close() {
        for (var t:targets) release(t);
        buffers.close();
        for(var t:textures) retire(t.image);
        emptyImages.values().forEach(this::retire);
        emptyImages.clear();
        sceneViews.clear();
        samplers.values().forEach(VulkanGpuSampler::close);
    }
}
