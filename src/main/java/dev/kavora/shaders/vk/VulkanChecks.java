package dev.kavora.shaders.vk;

import static org.lwjgl.vulkan.VK10.VK_SUCCESS;

public final class VulkanChecks {
    private VulkanChecks() {}

    public static void check(int result, String operation) {
        if (result != VK_SUCCESS) throw new IllegalStateException("Vulkan " + operation + " failed, VkResult " + result);
    }
}
