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

#include "effect.hpp"

namespace {
class XeSS final : public Session {
    Module sdk;
    xess_context_handle_t context{};
    xess_vk_init_params_t params{};
    decltype(&xessDestroyContext) destroy;
    decltype(&xessVKExecute) execute;
    PFN_vkCmdPipelineBarrier barrier;

    xess_vk_image_view_info image(Texture t, VkFormat format, bool full = false) const {
        return {t.view, t.image, Texture::range, format, full ? cfg.width : cfg.renderWidth,
                full ? cfg.height : cfg.renderHeight};
    }

public:
    XeSS(const Host& host, Config config) : Session(config), sdk(host, L"libxess.dll"),
            destroy(sdk.symbol<decltype(destroy)>("xessDestroyContext")),
            execute(sdk.symbol<decltype(execute)>("xessVKExecute")),
            barrier(reinterpret_cast<PFN_vkCmdPipelineBarrier>(host.getDeviceProc(host.device, "vkCmdPipelineBarrier"))) {}
    ~XeSS() override { if (context) destroy(context); }

    int32_t init(const Host& host) override {
        auto create = sdk.symbol<decltype(&xessVKCreateContext)>("xessVKCreateContext");
        auto build = sdk.symbol<decltype(&xessVKBuildPipelines)>("xessVKBuildPipelines");
        auto size = sdk.symbol<decltype(&xessGetInputResolution)>("xessGetInputResolution");
        if (!create || !build || !size || !destroy || !execute || !barrier) return -1;
        auto rc = create(host.instance, host.gpu, host.device, &context);
        if (rc < 0) return rc;
        auto& init = params;
        init.outputResolution = {cfg.width, cfg.height};
        init.qualitySetting = cfg.quality == 0 ? XESS_QUALITY_SETTING_AA :
                              xess_quality_settings_t(XESS_QUALITY_SETTING_QUALITY + 1 - cfg.quality);
        init.initFlags = XESS_INIT_FLAG_INVERTED_DEPTH | XESS_INIT_FLAG_ENABLE_AUTOEXPOSURE |
                         XESS_INIT_FLAG_RESPONSIVE_PIXEL_MASK;
        xess_2d_t input{};
        rc = size(context, &init.outputResolution, init.qualitySetting, &input);
        if (rc < 0) return rc;
        cfg.renderWidth = input.x;
        cfg.renderHeight = input.y;
        rc = build(context, VK_NULL_HANDLE, true, params.initFlags);
        return rc < 0 ? rc : 0;
    }

    int32_t activate() override {
        // xessVKInit may submit uploads to the application's graphics queue.
        auto start = sdk.symbol<decltype(&xessVKInit)>("xessVKInit");
        if (!start) return -1;
        auto rc = start(context, &params);
        return rc < 0 ? rc : 0;
    }

    int32_t record(const Frame& f) override {
        xess_vk_execute_params_t p{};
        p.colorTexture = image(f.color, VK_FORMAT_R16G16B16A16_SFLOAT);
        p.depthTexture = image(f.depth, VK_FORMAT_R32_SFLOAT);
        p.velocityTexture = image(f.motion, VK_FORMAT_R16G16_SFLOAT);
        p.responsivePixelMaskTexture = image(f.reactive, VK_FORMAT_R8_UNORM);
        p.outputTexture = image(f.output, VK_FORMAT_R16G16B16A16_SFLOAT, true);
        p.jitterOffsetX = f.jitterX;
        p.jitterOffsetY = -f.jitterY;
        p.exposureScale = 1;
        p.resetHistory = f.reset;
        p.inputWidth = cfg.renderWidth;
        p.inputHeight = cfg.renderHeight;
        inputs(barrier, f, true, true);
        auto rc = execute(context, f.cmd, &p);
        inputs(barrier, f, false, true);
        return rc < 0 ? rc : 0;
    }
};
}

static std::unique_ptr<Session> makeSession(const Host& host, const Config& cfg) {
    if (cfg.effect != Reconstruction) return {};
    return std::make_unique<XeSS>(host, cfg);
}
