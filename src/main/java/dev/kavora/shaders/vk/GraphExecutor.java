package dev.kavora.shaders.vk;

import dev.kavora.shaders.shader.spi.ShaderFrame;
import dev.kavora.shaders.world.WorldInputs;
import dev.kavora.shaders.terrain.DynamicScene;
import dev.kavora.shaders.terrain.TerrainGeometry;
import dev.kavora.shaders.shader.spi.PackAdapter;
import dev.kavora.shaders.terrain.SceneCapture.Layers;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.backend.vulkan.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import dev.kavora.shaders.vk.SceneSpec.Stage;
import java.util.function.Supplier;
import java.util.function.IntFunction;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.util.vma.VmaAllocationInfo;
import org.lwjgl.vulkan.*;

import static dev.kavora.shaders.vk.VulkanChecks.check;
import static dev.kavora.shaders.vk.PackResources.*;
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
    private final SceneBindings scene;
    private final ArrayList<Upload> uploads=new ArrayList<>();
    private GraphPipelines kernels;
    private final DynamicScene dynamic;
    private long worldBuffer, worldAllocation, allocatedBytes;
    private long heldBuffer, heldAllocation, heldCapacity;
    private GpuProfile profile;
    private final TerrainGeometry geometry;
    private RayScene rayScene;
    private boolean closed, fresh=true, distantDirty;

    public GraphExecutor(GraphPlan plan,WorldInputs worldInputs,TerrainGeometry geometry,
                         DynamicScene dynamic,boolean horizon,PipelineJob preparation) throws IOException {
        this.dynamic=dynamic;
        this.geometry=geometry;
        this.plan=plan;
        spec=plan.spec;
        capabilities=preparation.profile;
        device=capabilities.backend;
        encoder=device.createCommandEncoder();
        worldInputs.validate(capabilities.storageRange,capabilities.allocationLimit);
        localBytes=worldInputs.bytes();
        var layout=!spec.distant() ? new WorldLayout(localBytes,localBytes) : WorldLayout.plan(capabilities,localBytes,horizon,spec.reads(Input.models));
        surfaceOffset=layout.surfaceOffset();
        worldBytes=layout.worldBytes();
        var ready=preparation.take();
        kernels=ready.kernels();
        batch=ready.batch();
        var streams=new java.util.HashMap<>(worldInputs.streams());
        if (geometry.changes!=null) streams.put(Input.meshChanges,geometry.changes);
        if (geometry.resident!=null) streams.put(Input.mesh,geometry.resident.stream);
        streams.putAll(dynamic.streams());
        dynamic.textureLimit(kernels.textureLimit());
        resources=new PackResources(plan,capabilities,encoder,streams);
        scene=new SceneBindings(spec,resources,worldInputs,localBytes,surfaceOffset,worldBytes);
        try (MemoryStack s = MemoryStack.stackPush()) {
            if (batch!=null) plan.spaces.forEach((key,def) -> spaces.put(key,
                    new Space(new BatchWorkspace(batch,device,encoder,spec.data.batch.spaces().get(key).mode()),
                            def.size(),def.clear())));
            resources.initialize(batch!=null);
            if (worldBytes!=0) initializeWorld(s);
            profile=GpuProfile.open(device,plan);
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
        var replacement=new GraphPipelines(spec,capabilities,directory,kernels,batch!=null,ignored -> {});
        encoder.queueForDestroy(kernels::destroy);
        kernels=replacement;
        dynamic.textureLimit(kernels.textureLimit());
        fresh=true;
    }

    public IntFunction<TextureViewAndSampler> beginScene(boolean reset) {
        fresh|=reset;
        if (plan.sceneAccess.empty()) return null;
        resources.beginScene(fresh);
        return resources::sceneView;
    }

    public void mark(PackAdapter.Boundary boundary) {
        if (profile != null) profile.late(boundary.ordinal());
    }

    private boolean trace() {
        return spec.reads(Input.acceleration) && plan.vars.get("trace")!=0 && DeviceProfile.raysAvailable();
    }

    public void beginFrame() {
        // A world can close without another lighting dispatch.
        if (rayScene != null && (!trace() || rayScene.expired())) {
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

    public static boolean supports(RenderTarget target) {
        return target.hasDepth() && target.getColorTexture().getFormat()==GpuFormat.RGBA8_UNORM;
    }

    public boolean render(ShaderFrame frame,boolean historyValid,float deltaSeconds,
                          RenderTarget target,java.util.Map<Input,ByteBuffer> uniforms,ByteBuffer mobile,
                          Supplier<Layers> layers,Map<Stage,Runnable> draws) {
        if (closed || !supports(target)) {
            draws.values().forEach(Runnable::run);
            uploads.clear();
            return false;
        }
        try (MemoryStack stack=MemoryStack.stackPush()) {
            for (var stage:spec.schedule.at(0)) {
                var draw=draws.get(stage);
                if (draw!=null) draw.run();
            }
            var cmd=encoder.allocateAndBeginTransientCommandBuffer();
            if (profile!=null) profile.mark(cmd,1);
            VulkanCommandEncoder.memoryBarrier(cmd,stack);
            var inputs=frame.acquire(cmd,stack,historyValid,deltaSeconds);
            plan.vars.set("exports",inputs!=null);
            boolean reconstruct=frame.temporal()==ShaderFrame.Temporal.LOADER;
            fresh|=resources.resize(cmd,reconstruct,fresh);
            boolean matrix=prepareBatch(cmd,stack);
            geometry.prepare();
            plan.vars.set("terrainSlots",geometry.resident==null?0:geometry.resident.slots());
            var captured=layers.get();
            scene.observe(captured,plan.vars);
            plan.prepare(fresh,distantDirty,matrix,uniforms.get(Input.parameters));
            if (trace()) {
                if (rayScene==null) rayScene=spec.terrainRays()
                        ? new TerrainScene(capabilities,encoder,geometry,spec.triangles)
                        : new PrimitiveScene(capabilities,encoder,resources.buffers,plan);
                rayScene.collect();
            }
            int bytes=copyWorld(cmd,stack)+resources.buffers.prepare(cmd,stack);
            var sets=bindings(stack,inputs,target,captured,uniforms);
            kernels.textures(encoder,dynamic.textures(),target.getColorTextureView(),resources.sampler("nearest"));
            if (spec.reads(Input.lights)) {
                bytes+=mobile.remaining();
                uploadHeld(cmd,stack,sets.get(spec.slot(Input.lights)),mobile);
            }
            if (matrix) for (var space:spaces.values()) if (space.clear.test()) space.workspace.clearHeader(cmd);
            // Uploads and graph programs can feed vertex, attachment, sampled,
            // storage and indirect consumers. The graph has no declared read/write
            // sets yet, so order consecutive producers with RenderPearl's sync2
            // dependency. A skipped operation contributes no new writes.
            VulkanCommandEncoder.memoryBarrier(cmd,stack);
            int mark=2;
            if (profile!=null) profile.mark(cmd,mark);
            Space active=null;
            for(var op:plan.operations) {
                var pass=op.pass;
                if (pass.index!=0) for (var stage:spec.schedule.at(pass.index)) {
                    if (profile!=null) profile.mark(cmd,++mark);
                    var draw=draws.get(stage);
                    if (draw!=null) {
                        resources.beforeDraw(stage);
                        cmd=draw(cmd,stack,draw);
                        scene.bind(stack,sets,inputs,target,layers.get(),worldBuffer);
                    }
                }
                if (pass.index>0 && profile!=null) profile.mark(cmd,++mark);
                cmd=frame.checkpoint(cmd,stack,pass.index,plan.operations.length,op.checkpoint.test());
                boolean available=capabilities.allows(pass.requires,matrix);
                boolean scheduled=op.scheduled(available);
                // An unchanged acceleration structure must still be bound in
                // this frame's descriptor set, even when its build is cached.
                if (pass.kind==Pass.Kind.acceleration) {
                    if (available && op.when.test() && rayScene!=null && trace()) {
                        plan.vars.set("rays",rayScene.bind(cmd,stack,sets,spec,scheduled));
                        VulkanCommandEncoder.memoryBarrier(cmd,stack);
                        if (scheduled) op.completed();
                    }
                    continue;
                }
                if (!scheduled) continue;
                if (pass.workspace!=null) {
                    var next=spaces.get(pass.workspace);
                    if (!matrix || next==null) throw new IllegalStateException("Inactive workspace in " + pass);
                    if (next!=active) next.workspace.bind(stack,sets);
                    active=next;
                }
                switch(pass.kind) {
                    case copy -> resources.copy(cmd,stack,pass.copy);
                    case batch -> active.workspace.run(cmd,stack,sets);
                    case program -> {
                        if (reconstruct && spec.data.presentation.boundary(pass)) frame.reconstruct(cmd,stack);
                        else kernels.run(encoder,cmd,op,sets,resources);
                    }
                }
                VulkanCommandEncoder.memoryBarrier(cmd,stack);
                op.completed();
            }
            if (profile!=null) profile.mark(cmd,++mark);
            frame.finish(cmd,stack,resources.output(),resources.foreground());
            if (profile!=null) {
                profile.mark(cmd,++mark);
                long total=allocatedBytes+resources.bytes()+frame.allocatedBytes()+(rayScene==null?0:rayScene.bytes());
                for(var space:spaces.values()) total+=space.workspace.allocatedBytes;
                profile.record(target.width,target.height,bytes,total);
            }
            check(vkEndCommandBuffer(cmd),"shader pack commands");
            encoder.execute(cmd);
            fresh=distantDirty=false;
            resources.publish();
            plan.commit();
            geometry.publish();
            return true;
        }
    }

    private VkCommandBuffer draw(VkCommandBuffer cmd,MemoryStack stack,Runnable sceneDraw) {
        check(vkEndCommandBuffer(cmd),"graph before scene draw");
        encoder.execute(cmd);
        sceneDraw.run();
        var next=encoder.allocateAndBeginTransientCommandBuffer();
        VulkanCommandEncoder.memoryBarrier(next,stack);
        return next;
    }

    private VkWriteDescriptorSet.Buffer bindings(MemoryStack s,ShaderFrame.Inputs inputs,RenderTarget target,
            Layers layers,java.util.Map<Input,ByteBuffer> uniforms) {
        var sets=kernels.descriptors(s);
        scene.bind(s,sets,inputs,target,layers,worldBuffer);
        for (var block:uniforms.entrySet()) {
            var data=block.getValue();
            long alignment=device.getDeviceInfo().limits().minUniformOffsetAlignment();
            var params=encoder.transientMemory().uploadStaging(data,alignment,GpuBuffer.USAGE_UNIFORM);
            sets.get(spec.slot(block.getKey())).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                .pBufferInfo(VkDescriptorBufferInfo.calloc(1,s).buffer(((VulkanGpuBuffer)params.buffer()).vkBuffer())
                    .offset(params.offset()).range(data.remaining()));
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
        releaseHeld();
        if (worldBuffer != 0) encoder.queueForDestroy(() -> vmaDestroyBuffer(device.vma(), worldBuffer, worldAllocation));
    }
}
