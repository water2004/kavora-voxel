package dev.kavora.shaders.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import static org.lwjgl.vulkan.KHRAccelerationStructure.*;
import static org.lwjgl.vulkan.VK12.*;

/** Build a single identity instance over a pack buffer. There is no CPU
 * readback of the vertex data. Primitive indices follow the producer order. */
final class PrimitiveScene extends RayScene {
    private final GraphBuffers buffers;
    private final GraphPlan plan;
    private RayMemory.Tree bottom;
    private long lastAddress;
    private int lastCount;

    PrimitiveScene(DeviceProfile profile,VulkanCommandEncoder encoder,GraphBuffers buffers,GraphPlan plan) {
        super(profile,encoder);
        this.buffers=buffers;
        this.plan=plan;
    }

    @Override void update(VkCommandBuffer cmd,MemoryStack stack,boolean rebuild) {
        var source=buffers.buildInput(stack);
        var desc=plan.spec.primitives;
        double value=plan.primitiveCount.get();
        int count=(int)value;
        if (count!=value || count<0 || count>memory.maxPrimitives || count>source.bytes()/desc.type().bytes)
            throw new IllegalArgumentException("Invalid "+desc.type()+" count "+value+" for "+source.bytes()+" bytes");
        if (!rebuild && top!=null && lastAddress==source.address() && lastCount==count) return;
        close();
        if (count==0) return;
        var shape=VkAccelerationStructureGeometryKHR.calloc(1,stack).sType$Default()
                .flags(desc.opaque()?VK_GEOMETRY_OPAQUE_BIT_KHR:VK_GEOMETRY_NO_DUPLICATE_ANY_HIT_INVOCATION_BIT_KHR);
        switch (desc.type()) {
            case triangles -> {
                shape.geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR);
                var tri=shape.geometry().triangles().sType$Default().vertexFormat(VK_FORMAT_R32G32B32_SFLOAT)
                        .vertexStride(12).maxVertex(count*3-1).indexType(VK_INDEX_TYPE_NONE_KHR);
                tri.vertexData().deviceAddress(source.address());
            }
            case aabbs -> {
                shape.geometryType(VK_GEOMETRY_TYPE_AABBS_KHR);
                shape.geometry().aabbs().sType$Default().stride(24).data().deviceAddress(source.address());
            }
        }
        var job=VkAccelerationStructureBuildGeometryInfoKHR.calloc(1,stack).sType$Default()
                .type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
                .mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR).flags(TRACE).geometryCount(1).pGeometries(shape);
        var range=VkAccelerationStructureBuildRangeInfoKHR.calloc(stack).primitiveCount(count);
        bottom=memory.new Tree(job.get(0),new int[]{count},0);
        var edge=VkMemoryBarrier.calloc(1,stack).sType$Default()
                .srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT|VK_ACCESS_TRANSFER_WRITE_BIT)
                .dstAccessMask(VK_ACCESS_SHADER_READ_BIT|READ);
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT|VK_PIPELINE_STAGE_TRANSFER_BIT,
                BUILD_STAGE,0,edge,null,null);
        try (var scratch=memory.scratch(bottom.scratch)) {
            job.scratchData().deviceAddress(memory.align(scratch.address));
            vkCmdBuildAccelerationStructuresKHR(cmd,job,stack.pointers(range.address()));
        }
        edge.srcAccessMask(WRITE).dstAccessMask(READ);
        vkCmdPipelineBarrier(cmd,BUILD_STAGE,BUILD_STAGE,0,edge,null,null);

        instances=memory.input(VkAccelerationStructureInstanceKHR.SIZEOF+15);
        long offset=(-instances.address)&15L;
        var instance=VkAccelerationStructureInstanceKHR.create(instances.mapped+offset);
        var transform=instance.transform();
        for (int i=0;i<12;i++) transform.matrix(i,i%5==0?1f:0f);
        instance.instanceCustomIndex(0).mask(255).instanceShaderBindingTableRecordOffset(0)
                .flags(VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR)
                .accelerationStructureReference(bottom.address);
        instances.flush();
        buildTop(cmd,instances.address+offset,1);
        lastAddress=source.address();
        lastCount=count;
    }

    @Override public void close() {
        releaseTop();
        if (bottom!=null) bottom.close();
        bottom=null;
    }
}
