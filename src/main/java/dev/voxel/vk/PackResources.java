package dev.voxel.vk;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.backend.vulkan.*;
import java.io.IOException;
import java.nio.file.Files;
import java.util.*;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.*;
import org.lwjgl.vulkan.*;

import static dev.voxel.vk.VulkanChecks.check;
import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK12.*;

/** Immutable pack assets and viewport-dependent targets. Pairs swap only
 * after successful submission. All retirement uses the game device timeline. */
final class PackResources implements AutoCloseable {
    private record Buffer(int slot,long buffer,long allocation,long size) {}
    private record Texture(int slot,StorageImage image,long sampler) {}
    private static final class Target {
        final GraphPlan.Target plan;
        final StorageImage[] frames;
        int current;

        Target(GraphPlan.Target plan) {
            this.plan=plan;
            frames=new StorageImage[plan.publisher==null?1:2];
        }
    }
    private final ArrayList<Buffer> buffers=new ArrayList<>();
    private final ArrayList<Texture> textures=new ArrayList<>();
    private final ArrayList<Target> targets=new ArrayList<>();
    private final Map<String,VulkanGpuSampler> samplers=new HashMap<>();
    private final GraphPlan plan;
    private final PackSpec spec;
    private final DeviceProfile profile;
    private final VulkanDevice device;
    private final VulkanCommandEncoder encoder;
    private int rasterWidth,rasterHeight,rasterFormat;
    private StorageImage surface, depth, output;
    private long bytes;

    PackResources(GraphPlan plan,DeviceProfile profile,VulkanCommandEncoder encoder) {
        this.plan=plan;
        spec=plan.spec;
        for (var t:plan.targets) targets.add(new Target(t));
        this.profile=profile;
        device=profile.backend;
        this.encoder=encoder;
    }

    long bytes() { return bytes; }
    long output() { return output.image(); }
    // Publish only after a successful submission. A skipped producer must
    // leave the previous image visible even when other histories advance.
    void publish() {
        for (var t:targets) if (t.plan.w!=0 && t.plan.publisher!=null && t.plan.publisher.executed)
            t.current^=1;
    }

    long sampler(String name) {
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
        }).vkSampler();
    }

    private static int format(String value) {
        return switch (value) {
            case "r8" -> VK_FORMAT_R8_UNORM;
            case "rg8" -> VK_FORMAT_R8G8_UNORM;
            case "rgba8" -> VK_FORMAT_R8G8B8A8_UNORM;
            case "rg16" -> VK_FORMAT_R16G16_UNORM;
            case "r32ui" -> VK_FORMAT_R32_UINT;
            case "rgba16ui" -> VK_FORMAT_R16G16B16A16_UINT;
            case "rgba32ui" -> VK_FORMAT_R32G32B32A32_UINT;
            case "r32f" -> VK_FORMAT_R32_SFLOAT;
            case "r16f" -> VK_FORMAT_R16_SFLOAT;
            case "rg16f" -> VK_FORMAT_R16G16_SFLOAT;
            case "rgba16f" -> VK_FORMAT_R16G16B16A16_SFLOAT;
            case "rgba32f" -> VK_FORMAT_R32G32B32A32_SFLOAT;
            default -> throw new IllegalArgumentException("Unknown format " + value);
        };
    }

    void initialize(boolean batch) throws IOException {
        if (spec.data.buffers.length==0 && spec.data.textures.length==0) return;
        try (var stack=MemoryStack.stackPush()) {
            var cmd=encoder.allocateAndBeginTransientCommandBuffer();
            for (var b:spec.data.buffers) {
                if (b.bytes()<=0 || (b.bytes()&3)!=0 || b.bytes()>profile.storageRange || b.bytes()>profile.allocationLimit)
                    throw new IOException("Invalid storage buffer size " + b.bytes());
                var info=VkBufferCreateInfo.calloc(stack).sType$Default().size(b.bytes())
                        .usage(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT);
                var request=VmaAllocationCreateInfo.calloc(stack).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
                var result=VmaAllocationInfo.calloc(stack);
                var id=stack.mallocLong(1);
                var alloc=stack.mallocPointer(1);
                check(vmaCreateBuffer(device.vma(),info,request,id,alloc,result),"pack buffer");
                buffers.add(new Buffer(spec.slot(b.binding()),id.get(0),alloc.get(0),b.bytes()));
                bytes+=result.size();
                if (b.file()==null) vkCmdFillBuffer(cmd,id.get(0),0,b.bytes(),0);
                else {
                    var data=Files.readAllBytes(spec.file(b.file()));
                    if (data.length!=b.bytes()) throw new IOException("Invalid buffer " + b.file());
                    var mem=MemoryUtil.memAlloc(data.length);
                    try {
                        var src=encoder.transientMemory().uploadStaging(mem.put(data).flip(),4,GpuBuffer.USAGE_COPY_SRC);
                        var copy=VkBufferCopy.calloc(1,stack).srcOffset(src.offset()).size(data.length);
                        vkCmdCopyBuffer(cmd,((VulkanGpuBuffer)src.buffer()).vkBuffer(),id.get(0),copy);
                    } finally { MemoryUtil.memFree(mem); }
                }
            }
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
        int stride=switch(t.format()) {
            case "r8" -> 1;
            case "rg8","r16f" -> 2;
            case "rgba16f","rgba16ui" -> 8;
            case "rgba32f","rgba32ui" -> 16;
            default -> 4;
        };
        if (w<1 || h<1 || d<1 || (d>1 && layers>1) || levels>32-Integer.numberOfLeadingZeros(Math.max(w,Math.max(h,d))))
            throw new IOException("Invalid dimensions " + t.file());
        long filter=sampler(t.sampler());
        var image=StorageImage.sampled(device,w,h,d,layers,levels,format(t.format()));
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

    boolean resize(VkCommandBuffer cmd,MemoryStack s,boolean reconstruct,SurfaceRaster raster) {
        boolean reset=output==null;
        for (var t:targets) {
            var size=t.plan;
            var def=size.image;
            if (size.update(reconstruct)) {
                if (size.publisher==null) reset=true;
                release(t);
                if (size.w!=0) for (int i=0;i<t.frames.length;i++) {
                    t.frames[i]=track(StorageImage.create(device,size.w,size.h,size.d,format(def.format)));
                    t.frames[i].initialize(cmd,s,t.frames.length==2);
                }
            }
            if (def.binding==spec.data.output) {
                if (size.w!=plan.vars.get("outW") || size.h!=plan.vars.get("outH") || size.d!=1 || t.frames.length!=1 ||
                        !(def.format.equals("r32ui") || def.format.equals("rgba8")))
                    throw new IllegalArgumentException("Output must be a display-sized r32ui or rgba8 image");
                output=t.frames[0];
            }
        }
        if (output==null) throw new IllegalArgumentException("Pack did not allocate an output");
        if (spec.data.raster==null) return reset;
        int w=raster==null?1:(int)plan.vars.get("w"), h=raster==null?1:(int)plan.vars.get("h");
        int format=raster==null?VK_FORMAT_R32G32_UINT:raster.colorFormat;
        if (w==rasterWidth && h==rasterHeight && format==rasterFormat) return reset;
        retire(surface);
        retire(depth);
        surface=depth=null;
        surface=track(StorageImage.attachment(device,w,h,format,false));
        depth=track(StorageImage.attachment(device,w,h,SurfaceRaster.DEPTH,true));
        surface.initialize(cmd,s,false);
        depth.initialize(cmd,s,false,VK_IMAGE_ASPECT_DEPTH_BIT);
        rasterWidth=w;
        rasterHeight=h;
        rasterFormat=format;
        return true;
    }

    private StorageImage track(StorageImage image) {
        bytes+=image.allocatedBytes();
        return image;
    }

    void draw(SurfaceRaster raster,VkCommandBuffer cmd,VkWriteDescriptorSet.Buffer sets,int w,int h,int count) {
        if (raster!=null && count>0) raster.draw(cmd,sets,w,h,surface,depth,count);
    }

    void bind(MemoryStack s,VkWriteDescriptorSet.Buffer sets,long resolved) {
        for(var b:buffers) buffer(s,sets.get(b.slot),b.buffer,0,b.size);
        for(var t:textures) image(s,sets.get(t.slot),t.image.view(),t.sampler);
        if (surface!=null) {
            image(s,sets.get(spec.slot(Input.rasterColor)),surface.view(),sampler("nearest"));
            image(s,sets.get(spec.slot(Input.rasterDepth)),depth.view(),sampler("nearest"));
        }
        for(var t:targets) {
            if (t.plan.w==0) continue;
            var def=t.plan.image;
            long current=t.frames[t.current].view();
            image(s,sets.get(spec.slot(def.binding)),current,0);
            if (def.sampled>=0) image(s,sets.get(spec.slot(def.sampled)),current,sampler(def.sampler));
            if (def.previous>=0) image(s,sets.get(spec.slot(def.previous)),t.frames[t.current^1].view(),
                    def.samplePrevious?sampler(def.sampler):0);
        }
        if (resolved!=0) for(var t:spec.data.images) if (t.resolved)
            image(s,sets.get(spec.slot(t.sampled)),resolved,sampler(t.sampler));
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
        encoder.queueForDestroy(() -> image.destroy(device));
    }

    private void release(Target target) {
        for (var image:target.frames) retire(image);
        Arrays.fill(target.frames,null);
        target.current=0;
    }

    @Override public void close() {
        for (var t:targets) release(t);
        retire(surface);
        retire(depth);
        for(var b:buffers) encoder.queueForDestroy(()->vmaDestroyBuffer(device.vma(),b.buffer,b.allocation));
        for(var t:textures) encoder.queueForDestroy(()->t.image.destroy(device));
        samplers.values().forEach(VulkanGpuSampler::close);
    }
}
