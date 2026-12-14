package dev.voxel.vk;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.io.IOException;
import java.nio.ByteBuffer;

import static org.lwjgl.vulkan.VK12.*;

/** Immutable Revelation fields. Their lifetime is independent of the swapchain. */
final class CloudFields {
    final StorageImage maps, body, curl;

    CloudFields(VulkanDevice device, VulkanCommandEncoder encoder) throws IOException {
        byte[] planes = read("maps", 4*(1024*1024*2 + 512*512*2 + 256*256 + 32*32));
        byte[] fbm = read("body", 128*128*128);
        byte[] vector = read("curl", 64*64*64*4);
        maps = StorageImage.sampled(device,1024,1,3,6,VK_FORMAT_R8G8B8A8_UNORM);
        try {
            body = StorageImage.sampled(device,128,128,1,8,VK_FORMAT_R16G16_UNORM);
            try {
                curl = StorageImage.sampled(device,64,64,1,7,VK_FORMAT_R8G8B8A8_UNORM);
                try {
                    upload(encoder,planes,fbm,vector);
                } catch (RuntimeException | Error e) {
                    curl.destroy(device);
                    throw e;
                }
            } catch (RuntimeException | Error e) {
                body.destroy(device);
                throw e;
            }
        } catch (RuntimeException | Error e) {
            maps.destroy(device);
            throw e;
        }
    }

    private static byte[] read(String name, int length) throws IOException {
        try (var in = CloudFields.class.getResourceAsStream("/sky/clouds/revelation_"+name+".bin")) {
            if (in == null) throw new IOException("Missing cloud field " + name);
            var data = in.readNBytes(length);
            if (data.length != length || in.read() != -1) throw new IOException("Invalid cloud field " + name);
            return data;
        }
    }

    // Two FP32 banks, each bias-first and input-major. Align each bank
    // to a vec4 before appending the six binary16 OPAC phase rows.
    private static final int BANK = (17*96 + 3*97*96 + 97)*4;
    private static final int STRIDE = (BANK+15)&~15;
    static final int NETWORK_BYTES = 2*STRIDE + 6*512*2;

    static void uploadNetwork(VulkanCommandEncoder encoder, VkCommandBuffer cmd, long buffer, long offset)
            throws IOException {
        var data = MemoryUtil.memAlloc(NETWORK_BYTES);
        try (var stack = MemoryStack.stackPush()) {
            try (var in = CloudFields.class.getResourceAsStream("/sky/clouds/cloud_neural_lighting.bin")) {
                if (in == null) throw new IOException("Missing cloud lighting weights");
                for (int i=0;i<2;i++) {
                    byte[] bank = in.readNBytes(BANK);
                    if (bank.length!=BANK) throw new IOException("Truncated cloud network");
                    data.position(i*STRIDE).put(bank);
                    while ((data.position()&15)!=0) data.putFloat(0);
                }
                if (in.read()!=-1) throw new IOException("Unexpected cloud network size");
            }
            data.put(read("phase",6*512*2));
            var src = encoder.transientMemory().uploadStaging(data.flip(),4,GpuBuffer.USAGE_COPY_SRC);
            var copy = org.lwjgl.vulkan.VkBufferCopy.calloc(1,stack);
            copy.srcOffset(src.offset()).dstOffset(offset).size(NETWORK_BYTES);
            vkCmdCopyBuffer(cmd,((VulkanGpuBuffer)src.buffer()).vkBuffer(),buffer,copy);
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    private void upload(VulkanCommandEncoder encoder, byte[] planes, byte[] fbm, byte[] vector) {
        var cmd = encoder.allocateAndBeginTransientCommandBuffer();
        var data = MemoryUtil.memAlloc(fbm.length*4);
        try (var stack = MemoryStack.stackPush()) {
            maps.initialize(cmd,stack,false);
            body.initialize(cmd,stack,false);
            curl.initialize(cmd,stack,false);
            // Layer 0 combines the weather and a repeating 512-square curl
            // tile. Layer 1 is ice detail. Auxiliary lookups in layer 2
            // occupy independent mip levels at their native resolutions.
            int weather = 4*1024*1024;
            int gradient = weather+4*256*256;
            int high = gradient+4*32*32;
            int twist = high+4*512*512;
            int ice = twist+4*512*512;
            data.put(planes,0,weather);
            for (int y=0;y<1024;y++) for (int x=0;x<1024;x++) {
                int src = twist+4*((y&511)*512+(x&511));
                data.put(4*(y*1024+x)+2,planes[src]).put(4*(y*1024+x)+3,planes[src+1]);
            }
            uploadLevels(encoder,cmd,maps,data.flip(),0,0,6,1024,1);
            uploadLevels(encoder,cmd,maps,data.clear().put(planes,ice,weather).flip(),1,0,6,1024,1);
            uploadLevels(encoder,cmd,maps,data.clear().put(planes,high,twist-high).flip(),2,1,1,512,1);
            uploadLevels(encoder,cmd,maps,data.clear().put(planes,weather,gradient-weather).flip(),2,2,1,256,1);
            uploadLevels(encoder,cmd,maps,data.clear().put(planes,gradient,high-gradient).flip(),2,5,1,32,1);

            // Store E[n] and E[n²] *before* filtering. Mips of n alone
            // erase fractional coverage at the condensation threshold.
            data.clear();
            for (byte sample : fbm) {
                int n = sample & 255;
                data.putShort((short)(n*257)).putShort((short)((n*n*257+127)/255));
            }
            uploadLevels(encoder,cmd,body,data.flip(),0,0,8,128,128);
            uploadLevels(encoder,cmd,curl,data.clear().put(vector).flip(),0,0,7,64,64);
            VulkanCommandEncoder.memoryBarrier(cmd,stack);
            ComputeKernels.check(vkEndCommandBuffer(cmd),"upload cloud fields");
            encoder.execute(cmd);
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    // Stage box-filtered levels directly. This avoids requiring linear
    // blits of the two-channel UNORM16 volume on the host device.
    private void uploadLevels(VulkanCommandEncoder encoder, VkCommandBuffer cmd, StorageImage image,
                              ByteBuffer data, int layer, int first, int count, int size, int depth) {
        try (var stack = MemoryStack.stackPush()) {
            var region = VkBufferImageCopy.calloc(1,stack);
            for (int level=0;level<count;level++) {
                var src = encoder.transientMemory().uploadStaging(data.duplicate(),4,GpuBuffer.USAGE_COPY_SRC);
                region.bufferOffset(src.offset());
                region.imageSubresource().set(VK_IMAGE_ASPECT_COLOR_BIT,first+level,layer,1);
                region.imageExtent().set(size,size,depth);
                vkCmdCopyBufferToImage(cmd,((VulkanGpuBuffer)src.buffer()).vkBuffer(),image.image(),
                        VK_IMAGE_LAYOUT_GENERAL,region);
                if (level+1==count) break;
                halve(data,size,depth,image==body);
                size /= 2;
                depth = Math.max(1,depth/2);
                data.limit(4*size*size*depth);
            }
        }
    }

    private static void halve(ByteBuffer data, int side, int depth, boolean wide) {
        int taps = depth==1 ? 4 : 8;
        int width = wide ? 2 : 1;
        int dst = 0;
        for (int z=0;z<depth;z+=2) for (int y=0;y<side;y+=2) for (int x=0;x<side;x+=2) {
            int base = 4*((z*side+y)*side+x);
            for (int c=0;c<4;c+=width) {
                int sum = taps/2;
                for (int i=0;i<taps;i++) {
                    int p = base+c+4*((i&1)+side*((i>>1&1)+side*(i>>2)));
                    sum += wide ? data.getShort(p)&65535 : data.get(p)&255;
                }
                if (wide) data.putShort(dst+c,(short)(sum/taps));
                else data.put(dst+c,(byte)(sum/taps));
            }
            dst += 4;
        }
    }

    long allocatedBytes() { return maps.allocatedBytes()+body.allocatedBytes()+curl.allocatedBytes(); }

    void destroy(VulkanDevice device) {
        maps.destroy(device);
        body.destroy(device);
        curl.destroy(device);
    }
}
