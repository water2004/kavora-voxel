#include "probe.hpp"
#include "include/nvsdk_ngx_vk.h"

Status kv_probe_v1(const Host* host, Effect effect, char* details, uint32_t length) noexcept {
    Report info(details, length);
    try {
        NVSDK_NGX_FeatureCommonInfo common{};
        common.PathListInfo = { &host->directory, 1 };
        NVSDK_NGX_FeatureDiscoveryInfo query{};
        query.SDKVersion = NVSDK_NGX_Version_API;
        query.FeatureID = effect == Reconstruction ? NVSDK_NGX_Feature_SuperSampling : NVSDK_NGX_Feature_FrameGeneration;
        query.Identifier.IdentifierType = NVSDK_NGX_Application_Identifier_Type_Project_Id;
        query.Identifier.v.ProjectDesc = { "ba614993-ebf7-4ec1-8353-4dfd5186421b", NVSDK_NGX_ENGINE_TYPE_CUSTOM, KV_ENGINE_VERSION };
        query.ApplicationDataPath = host->directory;
        query.FeatureInfo = &common;

        Requirements extensions;
        uint32_t count = 0;
        VkExtensionProperties* names = nullptr;
        auto result = NVSDK_NGX_VULKAN_GetFeatureInstanceExtensionRequirements(&query, &count, &names);
        if (NVSDK_NGX_FAILED(result)) return info.result(Failed, "NGX instance query 0x%x", unsigned(result));
        for (uint32_t i = 0; i < count; ++i) extensions.check(host->instanceExtensions, names[i].extensionName);
        if (!host->gpu) return extensions.finish(info);
        NVSDK_NGX_FeatureRequirement support{};
        result = NVSDK_NGX_VULKAN_GetFeatureRequirements(host->instance, host->gpu, &query, &support);
        if (NVSDK_NGX_FAILED(result)) return info.result(
                result == NVSDK_NGX_Result_FAIL_FeatureNotSupported ? Unsupported : Failed,
                "GetFeatureRequirements 0x%x", unsigned(result));
        if (support.FeatureSupported != 0)
            return info.result(Unsupported, "NGX support mask 0x%x", unsigned(support.FeatureSupported));

        count = 0;
        names = nullptr;
        result = NVSDK_NGX_VULKAN_GetFeatureDeviceExtensionRequirements(host->instance, host->gpu, &query, &count, &names);
        if (NVSDK_NGX_FAILED(result)) return info.result(Failed, "NGX device query 0x%x", unsigned(result));
        for (uint32_t i = 0; i < count; ++i) extensions.check(host->deviceExtensions, names[i].extensionName);
        extensions.check(host->deviceExtensions, "vk12.bufferDeviceAddress");
        return extensions.finish(info);
    } catch (...) {
        return info.result(Failed, "NGX discovery failed");
    }
}
