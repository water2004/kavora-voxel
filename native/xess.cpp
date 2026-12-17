#include "probe.hpp"
#include "inc/xess/xess_vk.h"

Status kv_probe_v1(const Host* host, Effect effect, char* details, uint32_t length) noexcept {
    Report info(details, length);
    if (effect == FrameGeneration) return info.result(Unavailable, "no Vulkan XeFG backend in this SDK");
    try {
        Module sdk(*host, L"libxess.dll");
        auto instance = sdk.symbol<decltype(&xessVKGetRequiredInstanceExtensions)>("xessVKGetRequiredInstanceExtensions");
        auto device = sdk.symbol<decltype(&xessVKGetRequiredDeviceExtensions)>("xessVKGetRequiredDeviceExtensions");
        if (!instance || !device) return info.result(Failed, "XeSS Vulkan entry points unavailable (%lu)", GetLastError());

        Requirements extensions;
        uint32_t count = 0, minVersion = 0;
        const char* const* names = nullptr;
        auto result = instance(&count, &names, &minVersion);
        if (result != XESS_RESULT_SUCCESS) return info.result(Failed, "XeSS instance query %d", int(result));
        for (uint32_t i = 0; i < count; ++i) extensions.check(host->instanceExtensions, names[i]);
        if (!host->gpu) {
            auto api = std::string("api.") + std::to_string(minVersion);
            extensions.check(nullptr, api.c_str());
            return extensions.finish(info);
        }
        if (host->apiVersion < minVersion) return info.result(Unsupported, "requires Vulkan %u.%u",
                VK_API_VERSION_MAJOR(minVersion), VK_API_VERSION_MINOR(minVersion));
        result = device(host->instance, host->gpu, &count, &names);
        if (result != XESS_RESULT_SUCCESS)
            return info.result(result == XESS_RESULT_ERROR_UNSUPPORTED_DEVICE ||
                               result == XESS_RESULT_ERROR_UNSUPPORTED_DRIVER ? Unsupported : Failed,
                               "XeSS device query %d", int(result));
        for (uint32_t i = 0; i < count; ++i) extensions.check(host->deviceExtensions, names[i]);
        auto features = sdk.symbol<decltype(&xessVKGetRequiredDeviceFeatures)>("xessVKGetRequiredDeviceFeatures");
        if (!features) return info.result(Failed, "XeSS feature entry point unavailable");
        void* chain = nullptr;
        result = features(host->instance, host->gpu, &chain);
        if (result != XESS_RESULT_SUCCESS) return info.result(Failed, "XeSS feature query %d", int(result));
        for (auto* p = static_cast<VkBaseOutStructure*>(chain); p; p = p->pNext) {
            // Never splice SDK-owned structures into the game's pNext chain.
            // Translate requests into the corresponding RenderPearl feature bits.
            switch (p->sType) {
                case VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2:
                    if (reinterpret_cast<VkPhysicalDeviceFeatures2*>(p)->features.shaderStorageImageWriteWithoutFormat)
                        extensions.check(host->deviceExtensions, "vk10.shaderStorageImageWriteWithoutFormat");
                    break;
                case VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_MUTABLE_DESCRIPTOR_TYPE_FEATURES_EXT:
                    if (reinterpret_cast<VkPhysicalDeviceMutableDescriptorTypeFeaturesEXT*>(p)->mutableDescriptorType)
                        extensions.check(host->deviceExtensions, "ext.mutableDescriptorType");
                    break;
                case VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES: {
                    auto flags = reinterpret_cast<VkPhysicalDeviceVulkan12Features*>(p);
                    if (flags->shaderInt8) extensions.check(host->deviceExtensions, "vk12.shaderInt8");
                    if (flags->scalarBlockLayout) extensions.check(host->deviceExtensions, "vk12.scalarBlockLayout");
                    break;
                }
                case VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES:
                    if (reinterpret_cast<VkPhysicalDeviceVulkan13Features*>(p)->shaderIntegerDotProduct)
                        extensions.check(host->deviceExtensions, "vk13.shaderIntegerDotProduct");
                    break;
                default:
                    return info.result(Unsupported, "unmapped XeSS feature structure %d", int(p->sType));
            }
        }
        return extensions.finish(info);
    } catch (...) {
        return info.result(Failed, "XeSS discovery failed");
    }
}
