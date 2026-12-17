package dev.voxel.vk;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkMemoryRequirements;

import java.io.EOFException;
import java.io.IOException;
import java.nio.channels.Channels;

import static org.lwjgl.vulkan.VK12.vkGetImageMemoryRequirements;

/** Immutable sampled data. RenderPearl owns upload ordering and deferred disposal. */
record TextureAsset(VulkanGpuTextureView view, long allocatedBytes) implements AutoCloseable {
    static TextureAsset load(VulkanDevice device, String file, GpuFormat format, int w, int h, int levels)
            throws IOException {
        var stream = TextureAsset.class.getResourceAsStream("/" + file);
        if (stream == null) throw new IOException("Missing texture data " + file);
        try (var input = Channels.newChannel(stream); var stack = MemoryStack.stackPush()) {
            var image = (VulkanGpuTexture)device.createTexture(file,
                    GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, format, w, h, 1, levels);
            try {
                var info = VkMemoryRequirements.calloc(stack);
                vkGetImageMemoryRequirements(device.vkDevice(), image.vkImage(), info);
                var encoder = device.createCommandEncoder();
                var data = MemoryUtil.memAlloc(w * h * format.blockSize());
                try {
                    for (int level = 0; level < levels; level++, w /= 2, h /= 2) {
                        data.clear().limit(w * h * format.blockSize());
                        while (data.hasRemaining()) {
                            if (input.read(data) < 0) throw new EOFException(file + " level " + level);
                        }
                        encoder.writeToTexture(image, data.flip(), level, 0, 0, 0, w, h);
                    }
                    if (stream.read() != -1) throw new IOException("Unexpected trailing data in " + file);
                } finally {
                    MemoryUtil.memFree(data);
                }
                return new TextureAsset((VulkanGpuTextureView)device.createTextureView(image, 0, levels), info.size());
            } catch (IOException | RuntimeException | Error e) {
                image.close();
                throw e;
            }
        }
    }

    @Override public void close() {
        var texture = view.texture();
        view.close();
        texture.close();
    }
}
