package dev.kavora.shaders.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import static org.lwjgl.vulkan.KHRAccelerationStructure.*;
import static org.lwjgl.vulkan.VK12.*;

/** Common TLAS lifetime and binding. Producers own only the source geometry,
 * BLAS construction and any extra hit data requested by the pack. */
abstract class RayScene implements AutoCloseable {
    static final int BUILD_STAGE = VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR;
    static final int READ = VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR;
    static final int WRITE = VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR;
    static final int TRACE = VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR;
    private final DeviceProfile profile;
    final RayMemory memory;
    RayMemory.Tree top;
    RayMemory.Buffer instances;

    RayScene(DeviceProfile profile,VulkanCommandEncoder encoder) {
        this.profile=profile;
        memory=new RayMemory(profile,encoder);
    }

    long bytes() { return memory.live; }
    boolean expired() { return false; }
    void collect() {}
    void bindSections(MemoryStack stack,VkWriteDescriptorSet.Buffer sets,PackSpec spec) {}
    abstract void update(VkCommandBuffer cmd,MemoryStack stack,boolean rebuild);

    final void buildTop(VkCommandBuffer cmd,long address,int count) {
        try (var s = MemoryStack.stackPush()) {
            var shape = VkAccelerationStructureGeometryKHR.calloc(1,s).sType$Default()
                    .geometryType(VK_GEOMETRY_TYPE_INSTANCES_KHR);
            shape.geometry().instances().sType$Default().data().deviceAddress(address);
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
                    .dstAccessMask(READ | VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
            vkCmdPipelineBarrier(cmd, BUILD_STAGE | VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                    0, visible, null, null);
        }
    }

    final boolean bind(VkCommandBuffer cmd,MemoryStack stack,VkWriteDescriptorSet.Buffer sets,
                       PackSpec spec,boolean rebuild) {
        try {
            update(cmd,stack,rebuild);
            if (top==null) return false;
            var binding=VkWriteDescriptorSetAccelerationStructureKHR.calloc(stack).sType$Default()
                    .pAccelerationStructures(stack.longs(top.handle));
            sets.get(spec.slot(Input.acceleration)).descriptorType(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR)
                    .pNext(binding.address());
            bindSections(stack,sets,spec);
            return true;
        } catch (IllegalArgumentException invalidPack) {
            throw invalidPack;
        } catch (RuntimeException failure) {
            profile.disableRays(failure);
            close();
            return false;
        }
    }

    final void releaseTop() {
        if (top!=null) top.close();
        if (instances!=null) instances.close();
        top=null;
        instances=null;
    }

    @Override public abstract void close();
}
