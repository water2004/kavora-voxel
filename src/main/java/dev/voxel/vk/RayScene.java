package dev.voxel.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import dev.voxel.terrain.TerrainGeometry;
import dev.voxel.terrain.TerrainGeometry.Section;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import java.util.LinkedHashMap;
import static dev.voxel.KavoraVoxel.LOG;
import static org.lwjgl.vulkan.KHRAccelerationStructure.*;
import static org.lwjgl.vulkan.VK12.*;

/** Immutable BLAS per accepted Sodium section, shared by successive camera frames. */
final class RayScene implements AutoCloseable {
    private static final int BUILD_STAGE = VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR;
    private static final int READ = VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR;
    private static final int WRITE = VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR;
    private static final int SLOT_BYTES = 32, HEADER_BYTES = 32;
    private static final int TRACE = VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR;
    private final DeviceProfile profile;
    private final RayMemory memory;
    private record Resident(RayMemory.Tree tree,int opaque,int candidates) {}
    private final LinkedHashMap<Section, Resident> sections = new LinkedHashMap<>();
    private final LinkedHashMap<Section, TerrainTriangles> pending = new LinkedHashMap<>();
    private final TerrainGeometry geometry;
    private final TrianglePlan policy;
    private final TrianglePlan.Intersection[][] groups;
    private RayMemory.Tree top;
    private RayMemory.Buffer instances;
    private int generation;
    private long tableBytes;
    private int builds;
    private long triangles;

    RayScene(DeviceProfile profile,VulkanCommandEncoder encoder,TerrainGeometry geometry,TrianglePlan policy) {
        this.geometry=geometry;
        generation=geometry.generation();
        this.policy=policy;
        groups=policy.compile();
        this.profile = profile;
        memory = new RayMemory(profile, encoder);
    }

    long bytes() { return memory.live; }
    boolean expired() { return generation!=geometry.generation(); }

    // Keep the last replacement even if the graph defers the acceleration
    // pass. Other consumers can immediately publish their own deltas.
    void collect() {
        if (expired()) close();
        for (var entry:geometry.pending().entrySet()) {
            var mesh=entry.getValue();
            var triangles=mesh==null ? null : new TerrainTriangles(mesh,policy,groups);
            pending.put(entry.getKey(),triangles==null || triangles.count()==0 ? null : triangles);
        }
    }

    private static void triangles(VkAccelerationStructureGeometryKHR g, long vertices, int quads, boolean solid) {
        g.sType$Default().geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR)
                .flags(solid ? VK_GEOMETRY_OPAQUE_BIT_KHR : VK_GEOMETRY_NO_DUPLICATE_ANY_HIT_INVOCATION_BIT_KHR);
        var tri = g.geometry().triangles().sType$Default().vertexFormat(VK_FORMAT_R32G32B32_SFLOAT)
                .vertexStride(12).maxVertex(quads * 6 - 1).indexType(VK_INDEX_TYPE_NONE_KHR);
        tri.vertexData().deviceAddress(vertices);
    }

    private void bottom(VkCommandBuffer cmd, int count, long bytes) {
        // One upload and one build command for this frame's changed sections.
        // Each build must have disjoint scratch storage within the batch.
        var offsets = MemoryUtil.memAllocPointer(count);
        try (var input = memory.input(bytes);
             var jobs = VkAccelerationStructureBuildGeometryInfoKHR.calloc(count);
             var shapes = VkAccelerationStructureGeometryKHR.calloc(2 * count);
             var ranges = VkAccelerationStructureBuildRangeInfoKHR.calloc(2 * count);
             var s = MemoryStack.stackPush()) {
            var copy = VkBufferCopy.calloc(1, s);
            long cursor = 0, scratchBytes = 0;
            int i = 0;
            for (var entry : pending.entrySet()) {
                var mesh = entry.getValue();
                if (mesh == null) continue;
                if (mesh.count() * 2L > memory.maxPrimitives)
                    throw new IllegalStateException("Section exceeds maxPrimitiveCount");
                mesh.vertices(input.view(cursor, mesh.vertexBytes()));
                int opaque = mesh.opaque(), alpha = mesh.count() - opaque;
                int n = opaque > 0 && alpha > 0 ? 2 : 1;
                int[] counts = new int[n];
                if (opaque > 0) {
                    triangles(shapes.get(2*i), input.address + cursor, opaque, true);
                    counts[0] = opaque * 2;
                }
                if (alpha > 0) {
                    triangles(shapes.get(2*i+n-1), input.address + cursor + opaque * 72L, alpha, false);
                    counts[n-1] = alpha * 2;
                }
                cursor += mesh.vertexBytes();
                for (int k=0; k<n; k++) ranges.get(2*i+k).primitiveCount(counts[k]);
                offsets.put(i, ranges.address(2*i));
                var job = jobs.get(i).sType$Default().type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
                        .mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR).flags(TRACE)
                        .geometryCount(n).pGeometries(VkAccelerationStructureGeometryKHR.create(shapes.address(2*i), n));
                var tree = memory.new Tree(job, counts, mesh.payloadBytes());
                sections.put(entry.getKey(), new Resident(tree,opaque,alpha));
                job.scratchData().deviceAddress(scratchBytes);
                scratchBytes += tree.scratch;
                if (mesh.payloadBytes()>0) {
                    mesh.payload(input.view(cursor,mesh.payloadBytes()));
                    copy.srcOffset(cursor).dstOffset(tree.tail).size(mesh.payloadBytes());
                    vkCmdCopyBuffer(cmd, input.handle, tree.storage.handle, copy);
                    cursor += mesh.payloadBytes();
                }
                builds++;
                triangles += mesh.count() * 2L;
                i++;
            }
            input.flush();
            try (var scratch = memory.scratch(scratchBytes)) {
                long base = memory.align(scratch.address);
                for (var job : jobs) job.scratchData().deviceAddress(base + job.scratchData().deviceAddress());
                vkCmdBuildAccelerationStructuresKHR(cmd, jobs, offsets);
            }
        } finally {
            MemoryUtil.memFree(offsets);
        }
    }

    private static int hash(Section key) {
        return key.x()*0x8da6b343 ^ key.y()*0xd8163841 ^ key.z()*0xcb1ab31f;
    }

    private void rebuildTop(VkCommandBuffer cmd) {
        int count = sections.size();
        if (count == 0) return;
        // One empty slot per entry on average, independent of render distance.
        // The 24-bit instance custom index addresses the shader table.
        if (count > memory.maxInstances || count >= 1 << 24)
            throw new IllegalStateException("Ray scene exceeds TLAS instance addressing");
        int capacity = Math.min(1 << 24, Integer.highestOneBit(count) << 2);
        tableBytes = HEADER_BYTES + (long)capacity * SLOT_BYTES;
        if (tableBytes > memory.maxTableBytes)
            throw new IllegalStateException("Ray section table exceeds maxStorageBufferRange");
        instances = memory.input(tableBytes + (long)count * VkAccelerationStructureInstanceKHR.SIZEOF + 15);
        long instanceOffset = tableBytes + ((-instances.address) & 15L);
        var table = instances.view(0, Math.toIntExact(tableBytes));
        MemoryUtil.memSet(table, 0);
        // Integer anchor moves only on topology changes. It preserves sub-block
        // precision even near the world border and requires no per-frame refit.
        Section anchor = sections.firstEntry().getKey();
        table.putInt(anchor.x()*16).putInt(anchor.y()*16).putInt(anchor.z()*16).putInt(capacity-1);
        var records = VkAccelerationStructureInstanceKHR.create(instances.mapped + instanceOffset, count);
        int index = 0, extent = 0;
        var used = new java.util.BitSet(capacity);
        for (var entry : sections.entrySet()) {
            var key = entry.getKey();
            var resident = entry.getValue();
            var tree = resident.tree;
            int slot = hash(key) & (capacity-1);
            while (used.get(slot)) slot = (slot+1) & (capacity-1);
            used.set(slot);
            table.position(HEADER_BYTES + SLOT_BYTES*slot);
            table.putInt(key.x()).putInt(key.y()).putInt(key.z()).putInt(1);
            table.putLong(tree.storage.address + tree.tail).putInt(resident.opaque).putInt(resident.candidates);
            int x = (key.x()-anchor.x())*16, y = (key.y()-anchor.y())*16, z = (key.z()-anchor.z())*16;
            extent = Math.max(extent, Math.max(Math.max(Math.abs(x), Math.abs(y)), Math.abs(z)));
            var instance = records.get(index++);
            var transform = instance.transform();
            transform.matrix(0,1).matrix(1,0).matrix(2,0).matrix(3,x)
                     .matrix(4,0).matrix(5,1).matrix(6,0).matrix(7,y)
                     .matrix(8,0).matrix(9,0).matrix(10,1).matrix(11,z);
            instance.instanceCustomIndex(slot).mask(0xff).instanceShaderBindingTableRecordOffset(0)
                    .flags(VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR)
                    .accelerationStructureReference(tree.address);
        }
        // Bound the ray by the actual scene plus Sodium's packed coordinate range.
        table.putFloat(16, (extent + 32f) * (float)Math.sqrt(3));
        instances.flush();
        try (var s = MemoryStack.stackPush()) {
            var shape = VkAccelerationStructureGeometryKHR.calloc(1,s).sType$Default()
                    .geometryType(VK_GEOMETRY_TYPE_INSTANCES_KHR);
            shape.geometry().instances().sType$Default().data().deviceAddress(instances.address + instanceOffset);
            var jobs = VkAccelerationStructureBuildGeometryInfoKHR.calloc(1,s).sType$Default()
                    .type(VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR)
                    .mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR).flags(TRACE).geometryCount(1).pGeometries(shape);
            var range = VkAccelerationStructureBuildRangeInfoKHR.calloc(s).primitiveCount(count);
            top = memory.new Tree(jobs.get(0), new int[]{count}, 0);
            try (var scratch = memory.scratch(top.scratch)) {
                jobs.scratchData().deviceAddress(memory.align(scratch.address));
                vkCmdBuildAccelerationStructuresKHR(cmd, jobs, s.pointers(range.address()));
            }
            var visible = VkMemoryBarrier.calloc(1,s).sType$Default().srcAccessMask(WRITE | VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(READ | VK_ACCESS_SHADER_READ_BIT);
            vkCmdPipelineBarrier(cmd, BUILD_STAGE | VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                    0, visible, null, null);
        }
    }

    private void update(VkCommandBuffer cmd) {
        if (expired()) close();
        if (pending.isEmpty()) return;
        long bytes = 0;
        int count = 0;
        boolean changed = false;
        for (var entry : pending.entrySet()) {
            var old = sections.remove(entry.getKey());
            if (old != null) {
                old.tree.close();
                changed = true;
            }
            var mesh = entry.getValue();
            if (mesh == null) continue;
            bytes += mesh.vertexBytes() + mesh.payloadBytes();
            count++;
        }
        if (count > 0 || changed) {
            releaseTop();
            if (count > 0) {
                bottom(cmd, count, bytes);
                try (var s = MemoryStack.stackPush()) {
                    var barrier = VkMemoryBarrier.calloc(1,s).sType$Default().srcAccessMask(WRITE).dstAccessMask(READ);
                    vkCmdPipelineBarrier(cmd, BUILD_STAGE, BUILD_STAGE, 0, barrier, null, null);
                }
            }
            rebuildTop(cmd);
        }
        pending.clear();
    }

    boolean bind(VkCommandBuffer cmd, MemoryStack s, VkWriteDescriptorSet.Buffer descriptors, PackSpec spec) {
        try {
            update(cmd);
            if (top == null) {
                return false;
            }
            var binding = VkWriteDescriptorSetAccelerationStructureKHR.calloc(s).sType$Default()
                    .pAccelerationStructures(s.longs(top.handle));
            descriptors.get(spec.slot(Input.acceleration)).descriptorType(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR).pNext(binding.address());
            descriptors.get(spec.slot(Input.geometry)).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(
                    VkDescriptorBufferInfo.calloc(1,s).buffer(instances.handle).range(tableBytes));
            return true;
        } catch (RuntimeException e) {
            profile.disableRays(e);
            close();
            return false;
        }
    }

    private void releaseTop() {
        if (top != null) top.close();
        if (instances != null) instances.close();
        top = null;
        instances = null;
    }

    @Override public void close() {
        if (builds > 0) LOG.info("KHR scene retired {} resident BLAS, {} builds, {} submitted triangles, {} MiB resident",
                sections.size(), builds, triangles, memory.live >> 20);
        releaseTop();
        for (var resident : sections.values()) resident.tree.close();
        pending.clear();
        sections.clear();
        generation = geometry.generation();
        builds = 0;
        triangles = 0;
    }
}
