package dev.kavora.shaders.vk;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import dev.kavora.shaders.world.SceneStream;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.util.vma.VmaAllocationInfo;
import org.lwjgl.vulkan.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Map;

import static dev.kavora.shaders.vk.VulkanChecks.check;
import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.VK12.*;

/** Typed scene streams have a host writer. Scratch buffers have a pack
 * writer and persist until their declared size changes. No device idle
 * or GPU readback is needed to grow either kind of storage. */
final class GraphBuffers implements AutoCloseable {
    private record Allocation(long buffer,long handle,long capacity,long bytes) {}
    private static final class Slot {
        final int index;
        final Expressions.Value size;
        final SceneStream stream;
        Allocation allocation;
        long range;
        int generation, submitted;

        Slot(int index,Expressions.Value size,SceneStream stream) {
            this.index=index;
            this.size=size;
            this.stream=stream;
        }
    }

    private final ArrayList<Slot> slots=new ArrayList<>();
    private final DeviceProfile profile;
    private final VulkanCommandEncoder encoder;
    private final long limit;
    private final int buildSlot;
    private final java.util.HashSet<Integer> vertexSlots=new java.util.HashSet<>();
    private Slot primitiveSource;
    private long bytes;

    GraphBuffers(GraphPlan plan,DeviceProfile profile,VulkanCommandEncoder encoder,Map<Input,SceneStream> streams) {
        this.profile=profile;
        this.encoder=encoder;
        limit=Math.min(profile.storageRange,profile.allocationLimit)&~3L;
        buildSlot=plan.spec.primitives==null || !DeviceProfile.raysAvailable()
                ? -1 : plan.spec.slot(plan.spec.primitives.binding());
        for (var b:plan.spec.data.imports.values()) if (b.vertex()) {
            int index=plan.spec.slot(b.binding());
            if (streams.keySet().stream().noneMatch(k->plan.spec.slot(k)==index))
                throw new IllegalArgumentException("Vertex input requires a scene stream: "+b.source());
            vertexSlots.add(index);
        }
        for (var b:plan.spec.data.buffers) if (b.vertex()) vertexSlots.add(plan.spec.slot(b.binding()));
        plan.bufferSizes.forEach((index,expression)->slots.add(new Slot(index,expression,null)));
        streams.forEach((input,stream)->slots.add(new Slot(plan.spec.slot(input),null,stream)));
    }

    long bytes() { return bytes; }

    record BuildInput(long address,long bytes) {}

    BuildInput buildInput(MemoryStack stack) {
        if (primitiveSource==null) throw new IllegalStateException("No addressable build buffer");
        var info=VkBufferDeviceAddressInfo.calloc(stack).sType$Default().buffer(primitiveSource.allocation.buffer);
        long address=vkGetBufferDeviceAddress(profile.backend.vkDevice(),info);
        if (address==0) throw new IllegalStateException("Missing primitive buffer address");
        return new BuildInput(address,primitiveSource.range);
    }

    private Allocation allocate(Slot slot,long size,MemoryStack stack) {
        int usage=VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT;
        if (vertexSlots.contains(slot.index)) usage|=VK_BUFFER_USAGE_VERTEX_BUFFER_BIT;
        if (slot.index==buildSlot) {
            primitiveSource=slot;
            usage|=VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT |
                    KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;
        }
        var info=VkBufferCreateInfo.calloc(stack).sType$Default().size(size)
                .usage(usage);
        var request=VmaAllocationCreateInfo.calloc(stack).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
        var result=VmaAllocationInfo.calloc(stack);
        var id=stack.mallocLong(1);
        var alloc=stack.mallocPointer(1);
        check(vmaCreateBuffer(profile.backend.vma(),info,request,id,alloc,result),"graph buffer");
        bytes+=result.size();
        return new Allocation(id.get(0),alloc.get(0),size,result.size());
    }

    private long size(double value) {
        long n=(long)value;
        if (value!=n || n<=0 || (n&3)!=0 || n>limit)
            throw new IllegalArgumentException("Expected a positive 4-byte aligned storage range <= "+limit+", got "+value);
        return n;
    }

    private void copy(VkCommandBuffer cmd,MemoryStack stack,Slot slot,int offset,ByteBuffer data) {
        int bytes=data.remaining();
        var src=encoder.transientMemory().uploadStaging(data,4,GpuBuffer.USAGE_COPY_SRC);
        var copy=VkBufferCopy.calloc(1,stack).srcOffset(src.offset()).dstOffset(offset).size(bytes);
        vkCmdCopyBuffer(cmd,((VulkanGpuBuffer)src.buffer()).vkBuffer(),slot.allocation.buffer,copy);
    }

    void load(PackSpec spec,PackSpec.Buffer buffer,VkCommandBuffer cmd,MemoryStack stack) throws IOException {
        var data=Files.readAllBytes(spec.file(buffer.file()));
        if (data.length!=Integer.parseInt(buffer.bytes())) throw new IOException("Invalid buffer "+buffer.file());
        var slot=new Slot(spec.slot(buffer.binding()),null,null);
        slot.range=size(data.length);
        slot.allocation=allocate(slot,slot.range,stack);
        slots.add(slot);
        copy(cmd,stack,slot,0,ByteBuffer.allocateDirect(data.length).put(data).flip());
    }

    int prepare(VkCommandBuffer cmd,MemoryStack stack) {
        int transferred=0;
        for (var slot:slots) {
            var old=slot.allocation;
            var stream=slot.stream;
            if (stream==null) {
                if (slot.size==null) continue;
                long required=size(slot.size.get());
                if (slot.range!=required) {
                    // A new logical extent invalidates scratch contents. The
                    // allocation can be reused across changing primitive counts.
                    if (old==null || old.capacity<required) {
                        long capacity=old==null?required:Math.min(limit,Long.highestOneBit(required-1)<<1);
                        slot.allocation=allocate(slot,capacity,stack);
                        retire(old);
                    }
                    slot.range=required;
                    vkCmdFillBuffer(cmd,slot.allocation.buffer,0,required,0);
                }
                continue;
            }
            // Runtime array length is the actual stream length, never the capacity.
            slot.range=size(Math.max(4,stream.bytes()));
            int cursor=slot.generation==stream.generation()?slot.submitted:0;
            if (old==null || old.capacity<slot.range) {
                long capacity=Math.min(limit,Long.highestOneBit(slot.range-1)<<1);
                slot.allocation=allocate(slot,capacity,stack);
                retire(old);
                cursor=0;
            }
            int prefix=Math.min(cursor,stream.bytes());
            for (int start=stream.nextChange(0); start<prefix;) {
                int end=Math.min(prefix,stream.changeEnd(start));
                try (var region=MemoryStack.stackPush()) {
                    copy(cmd,region,slot,start,stream.tail(start).limit(end-start));
                }
                transferred+=end-start;
                if (end==prefix) break;
                start=stream.nextChange(end);
            }
            if (stream.bytes()>cursor) {
                copy(cmd,stack,slot,cursor,stream.tail(cursor));
                transferred+=stream.bytes()-cursor;
            } else if (stream.bytes()==0 && (old==null || slot.generation!=stream.generation())) {
                vkCmdFillBuffer(cmd,slot.allocation.buffer,0,4,0);
            }
        }
        return transferred;
    }

    long vertex(int index,long bytes) {
        for (var slot:slots) if (slot.index==index && bytes<=slot.range) return slot.allocation.buffer;
        throw new IllegalArgumentException("Vertex input exceeds the declared buffer range");
    }

    void bind(MemoryStack stack,VkWriteDescriptorSet.Buffer sets) {
        for (var slot:slots) PackResources.buffer(stack,sets.get(slot.index),slot.allocation.buffer,0,slot.range);
    }

    void publish() {
        for (var slot:slots) if (slot.stream!=null) {
            slot.stream.published();
            slot.submitted=slot.stream.bytes();
            slot.generation=slot.stream.generation();
        }
    }

    private void retire(Allocation old) {
        if (old==null) return;
        bytes-=old.bytes;
        encoder.queueForDestroy(()->vmaDestroyBuffer(profile.backend.vma(),old.buffer,old.handle));
    }

    public void close() {
        for (var slot:slots) retire(slot.allocation);
        slots.clear();
    }
}
