package dev.voxel.vk;

import dev.voxel.shader.spi.ShaderFrame;
import dev.voxel.world.WorldInputs;
import dev.voxel.shader.spi.PackAdapter;
import dev.voxel.terrain.Terrain;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.util.vma.VmaAllocationInfo;
import org.lwjgl.vulkan.*;

import static dev.voxel.vk.VulkanChecks.check;
import static dev.voxel.vk.PackResources.*;
import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK12.*;

/**
 * Render thread only, outside active render passes. RenderPearl owns submission,
 * the command pool and the lifetime of staging memory. All work stays on its
 * combined graphics/compute queue. Images use RenderPearl's GENERAL convention.
 */
public final class GraphExecutor implements AutoCloseable {
    private record Upload(int offset,int size,GpuBufferSlice source) {}
    private record Space(BatchWorkspace workspace,Expressions.Value[] size,Expressions.Value clear) {}

    private final GraphPlan plan;
    private final PackSpec spec;
    private final DeviceProfile capabilities;
    private final VulkanDevice device;
    private final VulkanCommandEncoder encoder;
    private final PackResources resources;
    private final BatchPipelines batch;
    private final java.util.Map<String,Space> spaces=new java.util.LinkedHashMap<>();
    private final int worldBytes, localBytes, surfaceOffset;
    private final WorldInputs worldInputs;
    private final SurfaceRaster surfaces, mappedSurfaces;
    private final ArrayList<Upload> uploads=new ArrayList<>();
    private ComputeKernels kernels;
    private long worldBuffer, worldAllocation, allocatedBytes;
    private long heldBuffer, heldAllocation, heldCapacity;
    private GpuProfile profile;
    private RayScene rayScene;
    private boolean closed, fresh=true, distantDirty;

    public GraphExecutor(GraphPlan plan,WorldInputs worldInputs,boolean horizon,PipelineJob preparation) throws IOException {
        this.plan=plan;
        spec=plan.spec;
        capabilities=preparation.profile;
        device=capabilities.backend;
        encoder=device.createCommandEncoder();
        this.worldInputs=worldInputs;
        localBytes=worldInputs.bytes();
        var layout=!spec.distant() ? new WorldLayout(localBytes,localBytes) : WorldLayout.plan(capabilities,localBytes,horizon,spec.reads(PackSpec.Input.models));
        surfaceOffset=layout.surfaceOffset();
        worldBytes=layout.worldBytes();
        var ready=preparation.take();
        kernels=ready.kernels();
        batch=ready.batch();
        surfaces=ready.terrain();
        mappedSurfaces=ready.lab();
        resources=new PackResources(plan,capabilities,encoder);
        try (MemoryStack s = MemoryStack.stackPush()) {
            if (batch!=null) spec.data.batch.spaces().forEach((key,def) -> spaces.put(key,
                    new Space(new BatchWorkspace(batch,device,encoder,def.mode()),
                            plan.vars.compile(def.size()),plan.vars.compile(def.clear()))));
            resources.initialize();
            if (worldBytes!=0) initializeWorld(s);
            profile=GpuProfile.open(device,spec);
        } catch (IOException | RuntimeException | Error e) {
            close();
            throw e;
        }
    }

    private void initializeWorld(MemoryStack s) {
        var handle=s.mallocLong(1);
        var allocation=s.mallocPointer(1);
        var info=VkBufferCreateInfo.calloc(s).sType$Default().size(worldBytes)
                .usage(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        var alloc=VmaAllocationCreateInfo.calloc(s).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
        var allocInfo=VmaAllocationInfo.calloc(s);
        check(vmaCreateBuffer(device.vma(),info,alloc,handle,allocation,allocInfo),"voxel SSBO");
        worldBuffer=handle.get(0);
        worldAllocation=allocation.get(0);
        allocatedBytes=allocInfo.size();
        // Incremental uploads may take several frames to populate the volume.
        var cmd=encoder.allocateAndBeginTransientCommandBuffer();
        vkCmdFillBuffer(cmd,worldBuffer,0,worldBytes,0);
        check(vkEndCommandBuffer(cmd),"initial world clear");
        encoder.execute(cmd);
    }

    public void reload(Path directory) throws IOException {
        var replacement=new ComputeKernels(spec,capabilities,directory,kernels,batch!=null,ignored -> {});
        encoder.queueForDestroy(kernels::destroy);
        kernels=replacement;
        fresh=true;
    }

    public void mark(PackAdapter.Boundary boundary) {
        if (profile != null) profile.late(boundary.ordinal());
    }

    public void beginFrame() {
        // A world can close without another lighting dispatch.
        if (rayScene != null && (!RayMeshes.enabled() || rayScene.expired())) {
            rayScene.close();
            rayScene = null;
        }
        if (profile != null) profile.begin();
    }

    public void endFrame() {
        if (profile != null) profile.end();
    }

    public void beginWorldUpdate() {
        if (profile != null) profile.beginWorld();
    }

    public void beginDistantUpdate() {
        if (profile != null) profile.beginDistant();
    }

    public void endWorldUpdate(int pending) {
        if (profile != null) profile.endWorld(pending);
    }

    /** Stage dirty ranges immediately. Call render before the next command submission. */
    public void upload(int byteOffset, ByteBuffer data) {
        int size = data.remaining();
        if (size == 0) return;
        if (closed || !data.isDirect() || ((byteOffset | size) & 3) != 0 || byteOffset < 0 || byteOffset > worldBytes - size) {
            throw new IllegalArgumentException("Invalid world upload");
        }
        var source = encoder.transientMemory().uploadStaging(data, 4, GpuBuffer.USAGE_COPY_SRC);
        uploads.add(new Upload(byteOffset, size, source));
    }

    public void uploadDistant(int offset, ByteBuffer data) {
        upload(localBytes + offset, data);
        distantDirty = true;
    }

    public int distantBytes() { return surfaceOffset-localBytes; }
    public int surfaceBytes() { return worldBytes-surfaceOffset; }

    public void uploadSurface(int offset, ByteBuffer data) {
        upload(surfaceOffset+offset,data);
    }

    private final java.util.TreeMap<Integer,Integer> surfaceWrites = new java.util.TreeMap<>();

    private int copyWorld(VkCommandBuffer cmd, MemoryStack stack) {
        if (uploads.isEmpty()) return 0;
        var copy = VkBufferCopy.calloc(1, stack);
        int bytes = 0;
        surfaceWrites.clear();
        VkMemoryBarrier.Buffer overwrite = null;
        for (var upload : uploads) {
            // Several pages can cycle the same group during a single
            // streaming slice. A template can also reclaim a high group.
            // Order only intersecting transfer writes, leaving disjoint
            // copies free to execute concurrently.
            if (upload.offset>=localBytes) {
                int end=upload.offset+upload.size;
                var prior=surfaceWrites.lowerEntry(end);
                if (prior!=null && prior.getValue()>upload.offset) {
                    if (overwrite==null) overwrite=VkMemoryBarrier.calloc(1,stack).sType$Default()
                            .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                    vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT,
                            0,overwrite,null,null);
                    surfaceWrites.clear();
                }
                surfaceWrites.put(upload.offset,end);
            }
            var src = upload.source;
            copy.srcOffset(src.offset()).dstOffset(upload.offset).size(upload.size);
            vkCmdCopyBuffer(cmd, ((VulkanGpuBuffer) src.buffer()).vkBuffer(), worldBuffer, copy);
            bytes += upload.size;
            if (profile != null && upload.offset >= localBytes) profile.distantBytes += upload.size;
        }
        uploads.clear();
        return bytes;
    }

    // TransientMemory supports transfer sources but not storage descriptors.
    // Grow only on demand and retire replaced buffers on the device timeline.
    private void releaseHeld() {
        long buffer = heldBuffer, allocation = heldAllocation;
        if (buffer != 0) encoder.queueForDestroy(() -> vmaDestroyBuffer(device.vma(), buffer, allocation));
        allocatedBytes -= heldCapacity;
        heldBuffer = heldAllocation = heldCapacity = 0;
    }

    private void uploadHeld(VkCommandBuffer cmd, MemoryStack s, VkWriteDescriptorSet set, ByteBuffer data) {
        int bytes = data.remaining();
        if (bytes > heldCapacity) {
            long size = Math.max(bytes, heldCapacity * 2);
            releaseHeld();
            var info = VkBufferCreateInfo.calloc(s).sType$Default().size(size)
                    .usage(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT);
            var alloc = VmaAllocationCreateInfo.calloc(s).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
            var id = s.mallocLong(1);
            var allocation = s.mallocPointer(1);
            check(vmaCreateBuffer(device.vma(), info, alloc, id, allocation, null), "held lights");
            heldBuffer = id.get(0);
            heldAllocation = allocation.get(0);
            heldCapacity = size;
            allocatedBytes += heldCapacity;
        }
        if (bytes > 0) {
            var src = encoder.transientMemory().uploadStaging(data, 4, GpuBuffer.USAGE_COPY_SRC);
            var copy = VkBufferCopy.calloc(1, s).srcOffset(src.offset()).size(bytes);
            vkCmdCopyBuffer(cmd, ((VulkanGpuBuffer)src.buffer()).vkBuffer(), heldBuffer, copy);
        }
        // No reads in empty frames. Supply a valid descriptor without an allocation.
        set.descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(VkDescriptorBufferInfo.calloc(1,s)
                .buffer(bytes > 0 ? heldBuffer : worldBuffer).range(bytes > 0 ? bytes : 4));
    }

    public boolean matrixAvailable() {
        if (batch==null) return false;
        for(var space:spaces.values()) if (!space.workspace.available()) return false;
        return true;
    }

    private boolean prepareBatch(VkCommandBuffer cmd,MemoryStack stack) {
        if(batch==null) return false;
        if(!plan.enableBatch.test()) {
            for(var space:spaces.values()) space.workspace.release();
            return false;
        }
        for (var space:spaces.values())
            if (!space.workspace.prepare(cmd,stack,space.size[0].size(),space.size[1].size())) return false;
        return true;
    }

    public boolean render(ShaderFrame frame,boolean historyValid,float deltaSeconds,
                          RenderTarget target,ByteBuffer uniforms,ByteBuffer mobile,
                          GpuTextureView opaqueDepth,GpuTextureView opaqueColor,Terrain terrain,
                          GpuTextureView blockAtlas,GpuTextureView actorSun,int instances) {
        if (closed || target.getColorTexture().getFormat()!=GpuFormat.RGBA8_UNORM || !target.hasDepth()) {
            uploads.clear();
            return false;
        }
        try (MemoryStack stack=MemoryStack.stackPush()) {
            var cmd=encoder.allocateAndBeginTransientCommandBuffer();
            if (profile!=null) profile.mark(cmd,1);
            VulkanCommandEncoder.memoryBarrier(cmd,stack);
            var inputs=frame.acquire(cmd,stack,historyValid,deltaSeconds);
            plan.vars.set("exports",inputs!=null);
            boolean reconstruct=frame.temporal()==ShaderFrame.Temporal.LOADER;
            boolean lab=terrain!=null && terrain.labIndex()!=null;
            var raster=lab?mappedSurfaces:surfaces;
            fresh |= resources.resize(cmd,stack,reconstruct,lab,raster);
            boolean matrix=prepareBatch(cmd,stack);
            plan.prepare(fresh,distantDirty,matrix);
            int bytes=copyWorld(cmd,stack);
            var sets=bindings(stack,inputs,target,opaqueDepth,opaqueColor,terrain,blockAtlas,actorSun,uniforms);
            if (spec.reads(PackSpec.Input.lights)) {
                bytes+=mobile.remaining();
                uploadHeld(cmd,stack,sets.get(spec.slot(PackSpec.Input.lights)),mobile);
            }
            if (matrix) for (var space:spaces.values()) if (space.clear.test()) space.workspace.clearHeader(cmd);
            var edge=VkMemoryBarrier.calloc(1,stack).sType$Default();
            edge.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT|VK_ACCESS_SHADER_WRITE_BIT);
            vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT|VK_PIPELINE_STAGE_VERTEX_SHADER_BIT,0,edge,null,null);
            if (profile!=null) profile.mark(cmd,2);
            edge.srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT|VK_ACCESS_SHADER_WRITE_BIT);
            Space active=null;
            for(var op:plan.operations) {
                var pass=op.pass;
                if (pass.index>0) {
                    vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                            0,edge,null,null);
                    if (profile!=null) profile.mark(cmd,2+pass.index);
                }
                if(op.checkpoint.test()) cmd=frame.checkpoint(cmd,stack);
                if (!op.scheduled()) continue;
                if (pass.workspace!=null) {
                    var next=spaces.get(pass.workspace);
                    if (!matrix || next==null) throw new IllegalStateException("Inactive workspace in " + pass);
                    if (next!=active) next.workspace.bind(stack,sets);
                    active=next;
                }
                switch(pass.kind) {
                    case acceleration -> {
                        if (RayMeshes.enabled()) {
                            if (rayScene==null) rayScene=new RayScene(capabilities,encoder);
                            plan.vars.set("rays",rayScene.bind(cmd,stack,sets,spec));
                        }
                    }
                    case raster -> resources.draw(raster,cmd,sets,target.width,target.height,instances);
                    case batch -> active.workspace.run(cmd,stack,sets);
                    case reconstruct -> {
                        if (reconstruct) frame.reconstruct(cmd,stack);
                        else kernels.run(encoder,cmd,op,sets);
                    }
                    case compute -> kernels.run(encoder,cmd,op,sets);
                }
                op.completed();
            }
            if (profile!=null) profile.mark(cmd,plan.operations.length+2);
            frame.finish(cmd,stack,resources.output());
            if (profile!=null) {
                profile.mark(cmd,plan.operations.length+3);
                long total=allocatedBytes+resources.bytes()+frame.allocatedBytes()+(rayScene==null?0:rayScene.bytes());
                for(var space:spaces.values()) total+=space.workspace.allocatedBytes;
                profile.record(target.width,target.height,bytes,total);
            }
            check(vkEndCommandBuffer(cmd),"shader pack commands");
            encoder.execute(cmd);
            fresh=distantDirty=false;
            resources.swap();
            return true;
        }
    }

    private static long view(GpuTextureView texture,long fallback) {
        return texture==null ? fallback : ((VulkanGpuTextureView)texture).vkImageView();
    }

    private VkWriteDescriptorSet.Buffer bindings(MemoryStack s,ShaderFrame.Inputs inputs,RenderTarget target,
            GpuTextureView opaqueDepth,GpuTextureView opaqueColor,Terrain terrain,GpuTextureView blockAtlas,
            GpuTextureView actorSun,ByteBuffer uniforms) {
        var sets=kernels.descriptors(s);
        long point=resources.sampler("nearest"), smooth=resources.sampler("linear");
        long depth=view(target.getDepthTextureView(),0), color=view(target.getColorTextureView(),0);
        boolean lab=terrain!=null && terrain.labIndex()!=null;
        for (var entry:spec.data.inputs.entrySet()) {
            var slot=sets.get(spec.slot(entry.getValue()));
            switch(entry.getKey()) {
                case color -> image(s,slot,color,smooth);
                case depth -> image(s,slot,depth,point);
                case opaqueDepth -> image(s,slot,view(opaqueDepth,depth),point);
                case opaqueColor -> image(s,slot,view(opaqueColor,color),smooth);
                case solid -> image(s,slot,view(terrain.solidData(),color),point);
                case translucent -> image(s,slot,view(terrain.translucentData(),color),point);
                case actorDepth -> image(s,slot,view(actorSun,depth),point);
                case atlas -> image(s,slot,view(blockAtlas,color),resources.sampler("mipmapped"));
                case labIndex -> image(s,slot,lab?view(terrain.labIndex(),color):color,point);
                case labSolid -> image(s,slot,lab?view(terrain.solidLab(),color):color,point);
                case labTranslucent -> image(s,slot,lab?view(terrain.translucentLab(),color):color,point);
                case voxels, blockModels, voxelIndex, areaSources, emitterBricks, precipitation -> {
                    var range=worldInputs.range(entry.getKey());
                    buffer(s,slot,worldBuffer,range.offset(),range.bytes());
                }
                case distant -> buffer(s,slot,worldBuffer,localBytes,distantBytes());
                case models -> buffer(s,slot,worldBuffer,surfaceOffset,surfaceBytes());
                case camera -> {
                    long alignment=device.getDeviceInfo().limits().minUniformOffsetAlignment();
                    var params=encoder.transientMemory().uploadStaging(uniforms,alignment,GpuBuffer.USAGE_UNIFORM);
                    slot.descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).pBufferInfo(VkDescriptorBufferInfo.calloc(1,s)
                            .buffer(((VulkanGpuBuffer)params.buffer()).vkBuffer()).offset(params.offset()).range(uniforms.remaining()));
                }
                case hdr -> { if (inputs!=null) image(s,slot,inputs.hdr(),0); }
                case frameDepth -> { if (inputs!=null) image(s,slot,inputs.depth(),0); }
                case motion -> { if (inputs!=null) image(s,slot,inputs.motion(),0); }
                case reactive -> { if (inputs!=null) image(s,slot,inputs.reactive(),0); }
                case lights, rasterColor, rasterDepth, acceleration, geometry -> { /* bound by their producer */ }
            }
        }
        resources.bind(s,sets,inputs==null?0:inputs.resolved());
        return sets;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (rayScene != null) rayScene.close();
        if (profile != null) profile.close();
        for(var space:spaces.values()) space.workspace.release();
        if(batch!=null) encoder.queueForDestroy(batch::destroy);
        resources.close();
        encoder.queueForDestroy(kernels::destroy);
        if (surfaces!=null) encoder.queueForDestroy(surfaces::destroy);
        if (mappedSurfaces!=null) encoder.queueForDestroy(mappedSurfaces::destroy);
        releaseHeld();
        if (worldBuffer != 0) encoder.queueForDestroy(() -> vmaDestroyBuffer(device.vma(), worldBuffer, worldAllocation));
    }
}
