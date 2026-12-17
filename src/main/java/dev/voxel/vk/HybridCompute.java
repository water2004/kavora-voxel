package dev.voxel.vk;

import dev.voxel.shader.spi.ShaderFrame;
import dev.voxel.shader.spi.PackAdapter;
import dev.voxel.terrain.Terrain;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.*;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.OptionalDouble;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.util.vma.VmaAllocationInfo;
import org.lwjgl.vulkan.*;

import static dev.voxel.vk.VulkanChecks.check;
import static dev.voxel.vk.WorldLayout.FIELD_BYTES;
import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK12.*;

/**
 * Render thread only, outside active render passes. RenderPearl owns submission,
 * the command pool and the lifetime of staging memory. All work stays on its
 * combined graphics/compute queue. Images use RenderPearl's GENERAL convention.
 */
public final class HybridCompute implements AutoCloseable {
    /** Pack choices that affect dispatch, resource sizes or cache validity. */
    public record Options(int shadowTexels, boolean fullClouds, boolean predictClouds, int glassTint, int absorption) {}

    private record Upload(int offset, int size, GpuBufferSlice source) {}

    private record Target(StorageImage image, int binding, VulkanGpuSampler sampler) {}
    private final ArrayList<Target> targets = new ArrayList<>();
    private static final int BINDINGS = 114;
    private final DeviceProfile capabilities;
    private final VulkanDevice device;
    private final VulkanCommandEncoder encoder;
    // Directional sweep. The 128 × 64 m cross-section projects to at most 144 m.
    private int shadowTexels, cloudWidth, cloudHeight;
    private CloudFields cloudFields;
    private final CloudPipelines cloudPipelines;
    private final CloudWorkspace cloudView, cloudMap;
    private int mapFrames;
    private final int worldBytes, localBytes, surfaceOffset;
    private SurfaceRaster surfaces, mappedSurfaces;
    private boolean mapped;
    private StorageImage surfaceData, surfaceDepth;
    private final boolean horizon;
    private final ArrayList<Upload> uploads = new ArrayList<>();
    private final StorageImage[] history = new StorageImage[2];
    private ComputeKernels kernels;
    private VulkanGpuSampler nearest, linear, periodic, mipmapped, longitude;
    private TextureAsset galaxy, stars, shadowNoise;
    private long worldBuffer, worldAllocation, allocatedBytes;
    private static final int HELD_BINDING = 108;
    private long heldBuffer, heldAllocation, heldCapacity;
    private int width, height, historyIndex;
    private StorageImage presented;
    private ShaderFrame.Size outputSize;
    private GpuProfile profile;
    private RayScene rayScene;
    private boolean closed, atmosphereDirty, distantDirty, orbitDirty;
    private float ridgeAngle;
    private float pageAngle = Float.NaN;
    private int pageGlass, pageWater;

    // The local light-space rectangle covers the diagonal of a 128x64
    // XY slice and its 128 blocks of Z. One virtual tile per workgroup.
    private static final int SUN_TILE = 8;
    private int shadowWidth() { return 144 * shadowTexels; }
    private int shadowHeight() { return 128 * shadowTexels; }

    public HybridCompute(int localBytes, boolean horizon, PipelineJob preparation) throws IOException {
        capabilities = preparation.profile;
        device = capabilities.backend;
        encoder = device.createCommandEncoder();
        this.localBytes = localBytes;
        this.horizon = horizon;
        WorldLayout layout = WorldLayout.plan(capabilities, localBytes, horizon);
        surfaceOffset = layout.surfaceOffset();
        worldBytes = layout.worldBytes();
        var ready = preparation.take();
        kernels = ready.kernels();
        cloudPipelines = ready.clouds();
        cloudView = new CloudWorkspace(cloudPipelines,device,encoder,false);
        cloudMap = new CloudWorkspace(cloudPipelines,device,encoder,true);
        surfaces = ready.terrain();
        mappedSurfaces = ready.lab();
        try (MemoryStack s = MemoryStack.stackPush()) {
            nearest = sampler(FilterMode.NEAREST);
            linear = sampler(FilterMode.LINEAR);
            mipmapped = new VulkanGpuSampler(device, AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE,
                    FilterMode.LINEAR, FilterMode.LINEAR, 1, OptionalDouble.empty());
            periodic = new VulkanGpuSampler(device, AddressMode.REPEAT, AddressMode.REPEAT,
                    FilterMode.LINEAR, FilterMode.LINEAR, 1, OptionalDouble.empty());
            longitude = new VulkanGpuSampler(device, AddressMode.REPEAT, AddressMode.CLAMP_TO_EDGE,
                    FilterMode.LINEAR, FilterMode.LINEAR, 1, OptionalDouble.empty());
            cloudFields = new CloudFields(device,encoder);
            galaxy = TextureAsset.load(device, "sky/galaxy.rg8", GpuFormat.RG8_UNORM, 8192, 1024, 6);
            stars = TextureAsset.load(device, "sky/stars.rgba8", GpuFormat.RGBA8_UNORM, 162, 6 * 162, 1);
            if (capabilities.rays()) {
                shadowNoise = TextureAsset.load(device, "voxel/shadow.rg8", GpuFormat.RG8_UNORM,
                        Pass.DISK_TILE, Pass.DISK_TILE, 1);
            }
            var handle = s.mallocLong(1);
            var allocation = s.mallocPointer(1);
            var info = VkBufferCreateInfo.calloc(s).sType$Default().size(worldBytes + FIELD_BYTES + CloudFields.PHASE_BYTES)
                .usage(VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT);
            var alloc = VmaAllocationCreateInfo.calloc(s).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
            var allocInfo = VmaAllocationInfo.calloc(s);
            check(vmaCreateBuffer(device.vma(), info, alloc, handle, allocation, allocInfo), "voxel SSBO");
            worldBuffer = handle.get(0);
            worldAllocation = allocation.get(0);
            allocatedBytes = allocInfo.size() + galaxy.allocatedBytes() + stars.allocatedBytes() + cloudFields.allocatedBytes()
                    + (shadowNoise == null ? 0 : shadowNoise.allocatedBytes());
            // Incremental uploads may take several frames to populate the volume.
            var cmd = encoder.allocateAndBeginTransientCommandBuffer();
            CloudFields.uploadPhase(encoder,cmd,worldBuffer,worldBytes+FIELD_BYTES);
            vkCmdFillBuffer(cmd, worldBuffer, 0, worldBytes, 0);
            check(vkEndCommandBuffer(cmd), "initial world clear");
            encoder.execute(cmd);
            profile = GpuProfile.open(device);
        } catch (IOException | RuntimeException | Error e) {
            close();
            throw e;
        }
    }

    public void reload(Path directory) throws IOException {
        var replacement = new ComputeKernels(capabilities, directory, kernels, cloudPipelines != null, ignored -> {});
        encoder.queueForDestroy(kernels::destroy);
        kernels = replacement;
        atmosphereDirty = orbitDirty = true;
    }

    private VulkanGpuSampler sampler(FilterMode filter) {
        return new VulkanGpuSampler(device, AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE,
            filter, filter, 1, OptionalDouble.of(0));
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

    public boolean cloudInferenceAvailable() {
        return cloudView.available() && cloudMap.available();
    }

    public boolean render(ShaderFrame frame, Options options, boolean historyValid, float deltaSeconds,
                          RenderTarget target, ByteBuffer uniforms, ByteBuffer mobile, GpuTextureView opaqueDepth, GpuTextureView opaqueColor,
                          Terrain terrain, GpuTextureView blockAtlas, GpuTextureView actorSun,
                          Skybox skybox, boolean bricksChanged, int skyStride, float lightAngle, float sunY, int particleRadius, int instances) {
        if (closed || target.getColorTexture().getFormat() != GpuFormat.RGBA8_UNORM || !target.hasDepth()) {
            uploads.clear();
            return false;
        }
        if (!uniforms.isDirect() || uniforms.remaining() == 0 || uniforms.remaining() > 16384) {
            throw new IllegalArgumentException("Invalid frame uniforms");
        }
        boolean daylight = skybox == Skybox.OVERWORLD;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var cmd = encoder.allocateAndBeginTransientCommandBuffer();
            if (profile != null) profile.mark(cmd, 1);
            // Wait for color/depth attachment stores, previous history and world reads.
            VulkanCommandEncoder.memoryBarrier(cmd, stack);
            var inputs = frame.acquire(cmd,stack,historyValid,deltaSeconds);
            boolean reconstruct = frame.temporal()==ShaderFrame.Temporal.LOADER;
            boolean lab = terrain.labIndex()!=null;
            int resolution = options.shadowTexels();
            int step=options.fullClouds() ? 1 : 2;
            int cw=Math.ceilDiv(target.width,step), ch=Math.ceilDiv(target.height,step);
            if (width!=target.width || height!=target.height || mapped!=lab || shadowTexels!=resolution ||
                    cloudWidth!=cw || cloudHeight!=ch || (history[0]==null)!=reconstruct || !frame.displaySize().equals(outputSize)) {
                cloudWidth=cw;
                cloudHeight=ch;
                shadowTexels=resolution;
                mapped = lab;
                outputSize = frame.displaySize();
                resize(cmd,stack,target.width,target.height,reconstruct);
            }
            boolean detail=daylight && options.predictClouds();
            if(!detail) {
                cloudView.release();
                cloudMap.release();
                mapFrames=0;
            }
            boolean predicted=detail && cloudPipelines!=null &&
                    cloudMap.prepare(cmd,stack,512,160) && cloudView.prepare(cmd,stack,cloudWidth,cloudHeight);
            // Every interleaved update consumes the same directional field
            // for one sweep. A discontinuity or a full refresh starts anew.
            boolean updateMap=predicted && skyStride!=0 && (skyStride==1 || mapFrames==0);
            if(predicted && skyStride!=0) mapFrames=updateMap ? skyStride-1 : mapFrames-1;
            int bytes = copyWorld(cmd, stack);
            long alignment = device.getDeviceInfo().limits().minUniformOffsetAlignment();
            var params = encoder.transientMemory().uploadStaging(uniforms, alignment, GpuBuffer.USAGE_UNIFORM);
            var sets = bindings(stack, inputs, target, opaqueDepth, opaqueColor, terrain, blockAtlas, actorSun, params, uniforms.remaining());
            bytes += mobile.remaining();
            uploadHeld(cmd, stack, sets.get(HELD_BINDING), mobile);
            var edge = VkMemoryBarrier.calloc(1, stack).sType$Default();
            if (predicted) {
                cloudView.clearVisibility(cmd);
                if(updateMap) cloudMap.clearVisibility(cmd);
                cloudMap.bind(stack,sets);
            }
            edge.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_VERTEX_SHADER_BIT,
                0, edge, null, null);
            if (profile != null) profile.mark(cmd, 2);
            edge.srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
            boolean rayActive = false;
            for (Pass pass : Pass.ORDER) {
                if (pass.ordinal() > 0) {
                    vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                            0, edge, null, null);
                    if (profile != null) profile.mark(cmd, 2 + pass.ordinal());
                }
                if (pass == (predicted ? Pass.SURFACES : Pass.LIGHTING))
                    cmd = frame.checkpoint(cmd,stack);
                switch (pass) {
                    case GEODESIC -> {
                        if (skybox == Skybox.END && orbitDirty) {
                            kernels.run(cmd, pass, sets, 128, 8);
                            orbitDirty = false;
                        }
                    }
                    case BRDF -> {
                        if (atmosphereDirty) kernels.run(cmd, pass, sets, 128, 96);
                    }
                    case TRANSMITTANCE -> {
                        if (atmosphereDirty) kernels.run(cmd, pass, sets, 256, 96);
                    }
                    case MULTISCATTER -> {
                        if (atmosphereDirty) kernels.run(cmd, pass, sets, 64, 32);
                    }
                    case CLOUD_NOISE -> {
                        if (atmosphereDirty) kernels.run(cmd, pass, sets, 96, 96, 96);
                    }
                    case CLOUD_SPECTRUM, CLOUD_WEATHER -> {
                        // One workgroup per line of the weather IFFT.
                        if (atmosphereDirty) kernels.run(cmd, pass, sets, 512 * 8, 8);
                    }
                    case CLOUD_PROFILE -> {
                        if (atmosphereDirty) kernels.run(cmd, pass, sets, 32 * 8, 64 * 8);
                    }
                    case CLOUD_SHADOW -> {
                        if (daylight && skyStride != 0) kernels.run(cmd, pass, sets, 192, 192);
                    }
                    case CLOUD_ROWS, CLOUD_COLUMNS -> {
                        if (daylight && skyStride != 0) kernels.run(cmd, pass, sets, 192 * 8, 8);
                    }
                    case BLOOM, GLARE -> kernels.run(cmd, pass, sets, (width + 3) / 4, (height + 3) / 4);
                    case PYRAMID -> kernels.run(cmd, pass, sets, (width + 7) / 8, (height + 7) / 8);
                    case EXPOSURE -> kernels.run(cmd, pass, sets, 8, 8);
                    case BOUNDS -> {
                        if (skybox != Skybox.NONE && horizon && (atmosphereDirty || distantDirty)) kernels.run(cmd, pass, sets, 256, 256);
                    }
                    case RIDGE -> {
                        // The cache selects the blocker, never the angle of its shadow.
                        // Rebuild when the ordering may drift, on a change of sweep
                        // direction, or as soon as the terrain changes.
                        if (skybox != Skybox.NONE && horizon && (atmosphereDirty || distantDirty || (lightAngle < 0) != (ridgeAngle < 0)
                                || Math.abs(lightAngle - ridgeAngle) >= .00016f)) {
                            kernels.run(cmd, pass, sets, 128*8, 24*8);
                            ridgeAngle = lightAngle;
                        }
                    }
                    case THERMAL -> {
                        if (skybox == Skybox.NONE && (atmosphereDirty || bricksChanged))
                            kernels.run(cmd, pass, sets, 40, 16, 40);
                    }
                    case RAY_BUILD -> {
                        if (daylight && RayMeshes.enabled()) {
                            if (rayScene == null) rayScene = new RayScene(capabilities, encoder);
                            rayActive = rayScene.bind(cmd, stack, sets, width, height);
                        } else if (rayScene != null) {
                            rayScene.close();
                            rayScene = null;
                        }
                    }
                    case RAY_VISIBILITY, RAY_FILTER, RAY_STABILIZE -> {
                        if (rayActive) kernels.run(cmd, pass, sets, width, height);
                    }
                    case LIGHTING, RAY_LIGHTING -> {
                        if ((pass == Pass.RAY_LIGHTING) == rayActive) kernels.run(cmd, pass, sets, width, height);
                    }
                    case SHADOW -> {
                        if (skybox != Skybox.NONE) kernels.run(cmd, pass, sets, shadowWidth(), shadowHeight());
                    }
                    case SUN_CLEAR -> {
                        if (!daylight || !horizon || rayActive) {
                            pageAngle = Float.NaN;
                            break;
                        }
                        int glass = options.glassTint(), water = options.absorption();
                        // Page keys are world anchored. Camera motion just requests
                        // new tiles. Geometry or light changes invalidate old depths.
                        if (atmosphereDirty || distantDirty || lightAngle != pageAngle || glass != pageGlass || water != pageWater)
                            kernels.run(cmd, pass, sets, shadowWidth() / SUN_TILE, 2 * (shadowHeight() / SUN_TILE));
                        pageAngle = lightAngle;
                        pageGlass = glass;
                        pageWater = water;
                    }
                    case SUN_REQUEST -> {
                        if (daylight && horizon && !rayActive) kernels.run(cmd, pass, sets, width, height);
                    }
                    case SUN_PAGES -> {
                        if (daylight && horizon && !rayActive) kernels.run(cmd, pass, sets, shadowWidth(), shadowHeight());
                    }
                    case SKYVIEW -> {
                        if (daylight && skyStride != 0) kernels.run(cmd, pass, sets, 192, 112);
                    }
                    case MAP_FEATURES -> {
                        if(updateMap) kernels.run(cmd,pass,sets,512,160,2);
                    }
                    case MAP_SCATTER -> {
                        if(updateMap) cloudMap.run(cmd,stack,sets);
                    }
                    case MAP_COMPOSE, ENVIRONMENT -> {
                        if(skyStride!=0 && (predicted==pass.predicted())) kernels.run(cmd,pass,sets,512,160/skyStride);
                    }
                    case STARLIGHT -> {
                        if (skybox == Skybox.END && skyStride != 0) kernels.run(cmd, pass, sets, 8, 8);
                    }
                    case WIND_ROWS, WIND_COLUMNS -> kernels.run(cmd, pass, sets, 128 * 8, 2 * 8);
                    case CAUSTIC_CLEAR, CAUSTIC_FILTER -> kernels.run(cmd, pass, sets, 128, 128, 8);
                    case CAUSTIC_TRACE -> kernels.run(cmd, pass, sets, 256, 256);
                    case WEATHER_CLEAR -> {
                        if (particleRadius > 0) kernels.run(cmd, pass, sets, Math.max(width,512), Math.max(height,1024));
                    }
                    case PRECIPITATION -> {
                        if (particleRadius > 0) {
                            int side = 2 * particleRadius + 5;
                            kernels.run(cmd, pass, sets, side * 8, side * 8);
                        }
                    }
                    case HIZ -> kernels.run(cmd, pass, sets, (width + 1) / 2, (height + 1) / 2);
                    case SPAN -> kernels.run(cmd, pass, sets, (width + 31) / 32, (height + 31) / 32);
                    case SUNLIGHT, IRRADIANCE, PANELS, FILTER -> kernels.run(cmd, pass, sets, 64, 64 * 40);
                    case FROXEL -> kernels.run(cmd, pass, sets, ((width + 7) / 8) * 8, ((height + 7) / 8) * 6);
                    case INTEGRATE -> kernels.run(cmd, pass, sets, (width + 7) / 8, (height + 7) / 8);
                    case SURFACES -> {
                        if (instances>0) (mapped ? mappedSurfaces : surfaces).draw(cmd,sets,width,height,surfaceData,surfaceDepth,instances);
                    }
                    case ISLANDS -> {
                        if (skybox == Skybox.END) kernels.run(cmd, pass, sets, width, height);
                    }
                    case GALAXY -> {
                        if (daylight && sunY < -.055f) kernels.run(cmd, pass, sets, width, height);
                    }
                    case CLOUD_FEATURES -> {
                        if(predicted) {
                            cloudView.bind(stack,sets);
                            kernels.run(cmd,pass,sets,cloudWidth,cloudHeight,2);
                        }
                    }
                    case CLOUD_SCATTER -> {
                        if (predicted) cloudView.run(cmd,stack,sets);
                    }
                    case CLOUD_COMPOSE, VOLUME -> {
                        if (daylight && (predicted == pass.predicted()))
                            kernels.run(cmd, pass, sets, cloudWidth, cloudHeight);
                    }
                    case INPUTS -> {
                        if (inputs != null) kernels.run(cmd,pass,sets,width,height);
                    }
                    case TEMPORAL -> {
                        if (reconstruct) frame.reconstruct(cmd,stack);
                        else kernels.run(cmd,pass,sets,width,height);
                    }
                    case RESOLVE -> kernels.run(cmd,pass,sets,outputSize.width(),outputSize.height());
                    case GLOSS -> kernels.run(cmd, pass, sets, (width + 1) / 2, (height + 1) / 2);
                    default -> kernels.run(cmd, pass, sets, width, height);
                }
            }
            if (profile != null) profile.mark(cmd, Pass.ORDER.length + 2);
            frame.finish(cmd,stack,presented.image());
            if (profile != null) {
                profile.mark(cmd, Pass.ORDER.length + 3);
                profile.record(width, height, bytes, allocatedBytes+frame.allocatedBytes()+cloudView.allocatedBytes+cloudMap.allocatedBytes
                        +(rayScene == null ? 0 : rayScene.bytes()));
            }
            check(vkEndCommandBuffer(cmd), "hybrid commands");
            encoder.execute(cmd);
            atmosphereDirty = distantDirty = false;
            historyIndex ^= 1;
            return true;
        }
    }

    private VkWriteDescriptorSet.Buffer bindings(MemoryStack s, ShaderFrame.Inputs inputs, RenderTarget target, GpuTextureView opaqueDepth,
                      GpuTextureView opaqueColor, Terrain terrain,
                      GpuTextureView blockAtlas, GpuTextureView actorSun, GpuBufferSlice params, int uniformBytes) {
        var sets = kernels.descriptors(s,BINDINGS);
        var solidData = terrain.solidData();
        var translucentData = terrain.translucentData();
        long point = nearest.vkSampler();
        long smooth = linear.vkSampler();
        long depth = ((VulkanGpuTextureView) target.getDepthTextureView()).vkImageView();
        long color = ((VulkanGpuTextureView) target.getColorTextureView()).vkImageView();
        image(s, sets.get(0), color, smooth);
        image(s, sets.get(1), depth, point);
        sets.get(2).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(VkDescriptorBufferInfo.calloc(1, s).buffer(worldBuffer).range(localBytes));
        sets.get(46).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(VkDescriptorBufferInfo.calloc(1, s)
            .buffer(worldBuffer).offset(localBytes).range(surfaceOffset-localBytes));
        sets.get(84).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(VkDescriptorBufferInfo.calloc(1,s)
            .buffer(worldBuffer).offset(surfaceOffset).range(surfaceBytes()));
        image(s,sets.get(85),surfaceData.view(),point);
        image(s,sets.get(86),surfaceDepth.view(),point);
        image(s,sets.get(87),mapped ? ((VulkanGpuTextureView)terrain.labIndex()).vkImageView() : color,point);
        image(s,sets.get(88),mapped ? ((VulkanGpuTextureView)terrain.solidLab()).vkImageView() : color,point);
        image(s,sets.get(89),mapped ? ((VulkanGpuTextureView)terrain.translucentLab()).vkImageView() : color,point);
        sets.get(3).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).pBufferInfo(VkDescriptorBufferInfo.calloc(1, s)
            .buffer(((VulkanGpuBuffer) params.buffer()).vkBuffer()).offset(params.offset()).range(uniformBytes));
        // The built-in shader owns all descriptor numbers. The loader only
        // exposes semantic views. Other packs may use unrelated layouts.
        if (inputs != null) {
            image(s,sets.get(109),inputs.hdr(),0);
            image(s,sets.get(110),inputs.depth(),0);
            image(s,sets.get(111),inputs.motion(),0);
            image(s,sets.get(112),inputs.reactive(),0);
        }
        image(s,sets.get(113),presented.view(),0);
        if (inputs != null && inputs.resolved()!=0) {
            image(s,sets.get(35),inputs.resolved(),smooth);
        } else {
            image(s, sets.get(4), history[historyIndex].view(), smooth);
            image(s, sets.get(5), history[historyIndex ^ 1].view(), VK_NULL_HANDLE);
            image(s, sets.get(35), history[historyIndex ^ 1].view(), smooth);
        }
        image(s, sets.get(9), opaqueDepth == null ? depth : ((VulkanGpuTextureView) opaqueDepth).vkImageView(), point);
        image(s, sets.get(12), opaqueColor == null ? color : ((VulkanGpuTextureView) opaqueColor).vkImageView(), smooth);
        sets.get(13).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(VkDescriptorBufferInfo.calloc(1, s)
            .buffer(worldBuffer).offset(worldBytes).range(FIELD_BYTES));
        image(s, sets.get(14), solidData == null ? color : ((VulkanGpuTextureView) solidData).vkImageView(), point);
        image(s, sets.get(15), translucentData == null ? color : ((VulkanGpuTextureView) translucentData).vkImageView(), point);
        image(s, sets.get(45), actorSun == null ? depth : ((VulkanGpuTextureView)actorSun).vkImageView(), point);
        image(s, sets.get(27), ((VulkanGpuTextureView) blockAtlas).vkImageView(), mipmapped.vkSampler());
        image(s, sets.get(82), galaxy.view().vkImageView(), longitude.vkSampler());
        image(s, sets.get(83), stars.view().vkImageView(), point);
        if (shadowNoise != null) image(s, sets.get(RayHistory.NOISE), shadowNoise.view().vkImageView(), point);
        image(s,sets.get(90),cloudFields.maps.view(),periodic.vkSampler());
        image(s,sets.get(91),cloudFields.body.view(),periodic.vkSampler());
        image(s,sets.get(92),cloudFields.curl.view(),periodic.vkSampler());
        sets.get(95).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(VkDescriptorBufferInfo.calloc(1,s)
            .buffer(worldBuffer).offset(worldBytes+FIELD_BYTES).range(CloudFields.PHASE_BYTES));
        for (Target t : targets) {
            if (t.binding < 0) continue; // The history pair swaps roles each frame.
            image(s, sets.get(t.binding), t.image.view(), VK_NULL_HANDLE);
            if (t.sampler != null) image(s, sets.get(t.binding + 1), t.image.view(), t.sampler.vkSampler());
        }
        return sets;
    }

    static void image(MemoryStack stack, VkWriteDescriptorSet set, long view, long sampler) {
        set.descriptorType(sampler == VK_NULL_HANDLE ? VK_DESCRIPTOR_TYPE_STORAGE_IMAGE : VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
        set.pImageInfo(VkDescriptorImageInfo.calloc(1, stack)
            .imageView(view).imageLayout(VK_IMAGE_LAYOUT_GENERAL).sampler(sampler));
    }

    private void resize(VkCommandBuffer cmd, MemoryStack s, int w, int h, boolean reconstruct) {
        releaseImages();
        int hdr = VK_FORMAT_R16G16B16A16_SFLOAT;
        var raster = mapped ? mappedSurfaces : surfaces;
        surfaceData = attachment(cmd,s,w,h,raster==null ? VK_FORMAT_R32G32_UINT : raster.colorFormat,false);
        surfaceDepth = attachment(cmd,s,w,h,SurfaceRaster.DEPTH,true);
        // Each target binds its storage image at i and an optional sampled view at i+1.
        // R32_UINT permits deterministic atomic rain coverage before RESOLVE
        // packs RGBA8 for the size-compatible copy into the game target.
        var display = create(cmd, s, 6, w, h, VK_FORMAT_R32_UINT, null);
        presented = outputSize.width()==w && outputSize.height()==h ? display :
                create(cmd,s,-1,outputSize.width(),outputSize.height(),VK_FORMAT_R32_UINT,null);
        create(cmd, s, 7, cloudWidth, cloudHeight, hdr, linear);     // volume
        create(cmd, s, 10, w, h, hdr, linear);                        // HDR composite
        create(cmd, s, 16, w, h, hdr, linear);                        // opaque radiance
        // Reverse Z maxima. The rightmost free strip next to 16x16 holds 32..256.
        create(cmd, s, 18, ((w+15)/16)*8, ((h+15)/16)*12, VK_FORMAT_R32_SFLOAT, nearest);
        create(cmd, s, 20, 512, 160, hdr, linear);                    // sky environment
        create(cmd, s, 22, 128, 256, hdr, null);                      // FFT scratch
        create(cmd, s, 23, 128, 128, hdr, periodic);                  // swell
        create(cmd, s, 25, 128, 128, hdr, periodic);                  // chop
        create(cmd, s, 28, 256, 96, hdr, linear);                     // optical transmittance
        create(cmd, s, 30, 64, 32, hdr, linear);                      // clear and wet multiple scattering
        create(cmd, s, 32, 192, 112, hdr, linear);                    // view and incident lighting
        create(cmd, s, 34, 1, 1, VK_FORMAT_R32G32B32A32_SFLOAT, null); // continuous EV even at high frame rates
        create(cmd, s, 36, (w+3)/4, (h+3)/4, hdr, linear);             // bloom source
        create(cmd, s, 38, ((w+63)/64)*8, ((h+63)/64)*12, hdr, linear); // 1/8 through 1/64
        create(cmd, s, 40, (w+3)/4, (h+3)/4, hdr, linear);             // glare
        // 48 radial intervals in an 8 x 6 atlas. Integrate columns in place.
        create(cmd, s, 42, ((w+7)/8)*8, ((h+7)/8)*6, hdr, linear);
        create(cmd, s, 44, shadowWidth(), shadowHeight(), VK_FORMAT_R16G16B16A16_UINT, null);
        // A second atlas worth of 8x8 virtual pages, allocated only for
        // the sparse terrain tree. Requests and resident tags share a table.
        int px = horizon ? shadowWidth() / SUN_TILE : 1;
        int py = horizon ? shadowHeight() / SUN_TILE : 1;
        create(cmd, s, 96, px, py * 2, VK_FORMAT_R32_UINT, null);
        create(cmd, s, 97, px * SUN_TILE, py * SUN_TILE, VK_FORMAT_R32G32B32A32_UINT, null);
        // Three terrain shadow boundaries, followed by 256² coverage distances.
        create(cmd, s, 47, horizon ? 1024 : 1, horizon ? 3136 : 1, VK_FORMAT_R32_SFLOAT, null);
        create(cmd, s, 48, 128, 128, 8, VK_FORMAT_R32_UINT, null);     // incident packets
        create(cmd, s, 49, 128, 128, 8, VK_FORMAT_R32_SFLOAT, periodic); // focused solar flux
        // VulkanGpuSampler in 26.3 sets U/V and leaves the calloc'd W
        // address mode at VK_SAMPLER_ADDRESS_MODE_REPEAT.
        create(cmd, s, 68, 96, 96, 96, hdr, periodic);
        create(cmd, s, 70, 512, 512, hdr, periodic);
        create(cmd, s, 93, 32, 64, 64, hdr, linear);                 // optical lengths by type, height and coverage
        create(cmd, s, 72, 192, 192, hdr, linear);
        create(cmd, s, 74, 128, 96, hdr, linear);                     // visible GGX integral
        create(cmd, s, 76, 512, 1024, VK_FORMAT_R32_UINT, nearest);    // rain slopes and their time derivative
        create(cmd, s, 78, 40, 16, 40, hdr, linear);                // broad thermal field
        create(cmd, s, 80, 1024, 129, hdr, linear);                   // End ray orbits
        atmosphereDirty = orbitDirty = true;
        mapFrames=0;
        if (!reconstruct) {
            history[0] = create(cmd, s, -1, w, h, hdr, null);
            history[1] = create(cmd, s, -1, w, h, hdr, null);
        }
        width = w;
        height = h;
        historyIndex = 0;
    }

    private StorageImage create(VkCommandBuffer cmd, MemoryStack s, int binding, int w, int h,
                                int format, VulkanGpuSampler sampler) {
        return create(cmd, s, binding, w, h, 1, format, sampler);
    }

    private StorageImage create(VkCommandBuffer cmd, MemoryStack s, int binding, int w, int h, int depth,
                                int format, VulkanGpuSampler sampler) {
        var image = StorageImage.create(device, w, h, depth, format);
        allocatedBytes += image.allocatedBytes();
        targets.add(new Target(image, binding, sampler));
        image.initialize(cmd, s, binding < 0);
        return image;
    }

    private StorageImage attachment(VkCommandBuffer cmd, MemoryStack s, int w, int h, int format, boolean z) {
        var image = StorageImage.attachment(device,surfaces==null ? 1 : w,surfaces==null ? 1 : h,format,z);
        allocatedBytes += image.allocatedBytes();
        targets.add(new Target(image,-1,null));
        image.initialize(cmd,s,false,z ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT);
        return image;
    }

    private void releaseImages() {
        for (Target t : targets) {
            allocatedBytes -= t.image.allocatedBytes();
            encoder.queueForDestroy(() -> t.image.destroy(device));
        }
        targets.clear();
        presented = history[0] = history[1] = null;
        width = height = 0;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (rayScene != null) rayScene.close();
        if (profile != null) profile.close();
        cloudView.release();
        cloudMap.release();
        if(cloudPipelines!=null) encoder.queueForDestroy(cloudPipelines::destroy);
        releaseImages();
        if (cloudFields != null) encoder.queueForDestroy(() -> cloudFields.destroy(device));
        if (shadowNoise != null) shadowNoise.close();
        if (stars != null) stars.close();
        if (galaxy != null) galaxy.close();
        if (longitude != null) longitude.close();
        if (mipmapped != null) mipmapped.close();
        if (linear != null) linear.close();
        if (periodic != null) periodic.close();
        if (nearest != null) nearest.close();
        encoder.queueForDestroy(kernels::destroy);
        if (surfaces!=null) encoder.queueForDestroy(surfaces::destroy);
        if (mappedSurfaces!=null) encoder.queueForDestroy(mappedSurfaces::destroy);
        releaseHeld();
        if (worldBuffer != 0) encoder.queueForDestroy(() -> vmaDestroyBuffer(device.vma(), worldBuffer, worldAllocation));
    }
}
