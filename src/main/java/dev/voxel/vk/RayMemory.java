package dev.voxel.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.util.vma.VmaAllocationInfo;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import static dev.voxel.vk.ComputeKernels.check;
import static org.lwjgl.util.vma.Vma.*;
import static org.lwjgl.vulkan.KHRAccelerationStructure.*;
import static org.lwjgl.vulkan.VK12.*;

/** Addressable VMA suballocations. Retire on RenderPearl's submit fence, including failed batches. */
final class RayMemory {
    private final VulkanDevice backend;
    private final VkDevice device;
    private final VulkanCommandEncoder encoder;
    private final int alignment;
    long live;

    RayMemory(VulkanDevice backend, VulkanCommandEncoder encoder) {
        this.backend = backend;
        this.device = backend.vkDevice();
        this.encoder = encoder;
        try (var s = MemoryStack.stackPush()) {
            var as = VkPhysicalDeviceAccelerationStructurePropertiesKHR.calloc(s).sType$Default();
            var props = VkPhysicalDeviceProperties2.calloc(s).sType$Default().pNext(as.address());
            vkGetPhysicalDeviceProperties2(device.getPhysicalDevice(), props);
            maxTableBytes = Integer.toUnsignedLong(props.properties().limits().maxStorageBufferRange());
            alignment = as.minAccelerationStructureScratchOffsetAlignment();
            maxInstances = Math.min(1L << 24, as.maxInstanceCount());
            maxPrimitives = as.maxPrimitiveCount();
        }
    }

    final long maxInstances, maxPrimitives, maxTableBytes;
    long align(long value) { return (value + alignment - 1) & -(long)alignment; }

    final class Buffer implements AutoCloseable {
        final long handle, allocation, address, mapped, bytes;
        private boolean closed;

        Buffer(long size, int usage, boolean host) {
            try (var s = MemoryStack.stackPush()) {
                var info = VkBufferCreateInfo.calloc(s).sType$Default().size(size)
                        .usage(usage | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT);
                var alloc = VmaAllocationCreateInfo.calloc(s).usage(VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
                if (host) alloc.flags(VMA_ALLOCATION_CREATE_HOST_ACCESS_SEQUENTIAL_WRITE_BIT |
                        VMA_ALLOCATION_CREATE_MAPPED_BIT);
                var result = VmaAllocationInfo.calloc(s);
                var out = s.mallocLong(1);
                var ptr = s.mallocPointer(1);
                check(vmaCreateBuffer(backend.vma(), info, alloc, out, ptr, result), "ray geometry buffer");
                handle = out.get(0);
                allocation = ptr.get(0);
                bytes = result.size();
                live += bytes;
                mapped = result.pMappedData();
                address = vkGetBufferDeviceAddress(device, VkBufferDeviceAddressInfo.calloc(s).sType$Default().buffer(handle));
                if (address == 0 || (host && mapped == 0)) {
                    close();
                    throw new IllegalStateException("Missing Vulkan ray buffer address");
                }
            }
        }

        ByteBuffer view(long offset, int length) {
            return MemoryUtil.memByteBuffer(mapped + offset, length).order(ByteOrder.nativeOrder());
        }

        void flush() { vmaFlushAllocation(backend.vma(), allocation, 0, VK_WHOLE_SIZE); }

        @Override public void close() {
            if (closed) return;
            closed = true;
            live -= bytes;
            encoder.queueForDestroy(() -> vmaDestroyBuffer(backend.vma(), handle, allocation));
        }
    }

    // The tail of a BLAS allocation contains its cutout UVs, surviving
    // exactly as long as the triangles those primitive indices refer to.
    final class Tree implements AutoCloseable {
        final Buffer storage;
        final long handle, address, tail;
        final long scratch;
        private boolean closed;

        Tree(VkAccelerationStructureBuildGeometryInfoKHR build, int[] counts, int extra) {
            try (var s = MemoryStack.stackPush()) {
                var sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(s).sType$Default();
                vkGetAccelerationStructureBuildSizesKHR(device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR,
                        build, counts, sizes);
                scratch = align(sizes.buildScratchSize());
                tail = (sizes.accelerationStructureSize() + 3) & ~3L;
                storage = new Buffer(tail + extra, VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR |
                        VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT, false);
                var info = VkAccelerationStructureCreateInfoKHR.calloc(s).sType$Default()
                        .buffer(storage.handle).size(sizes.accelerationStructureSize()).type(build.type());
                var result = s.mallocLong(1);
                int status = vkCreateAccelerationStructureKHR(device, info, null, result);
                if (status != VK_SUCCESS) {
                    storage.close();
                    check(status, "create acceleration structure");
                }
                handle = result.get(0);
                build.dstAccelerationStructure(handle);
                address = vkGetAccelerationStructureDeviceAddressKHR(device,
                        VkAccelerationStructureDeviceAddressInfoKHR.calloc(s).sType$Default().accelerationStructure(handle));
            }
        }

        @Override public void close() {
            if (closed) return;
            closed = true;
            // Destroy the object before releasing its backing buffer, even
            // if the engine changes the order in which it drains callbacks.
            live -= storage.bytes;
            encoder.queueForDestroy(() -> {
                vkDestroyAccelerationStructureKHR(device, handle, null);
                vmaDestroyBuffer(backend.vma(), storage.handle, storage.allocation);
            });
        }
    }

    Buffer input(long bytes) {
        return new Buffer(bytes, VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR |
                VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true);
    }

    Buffer scratch(long bytes) {
        return new Buffer(bytes + alignment, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, false);
    }
}
