#include "probe.hpp"
#include "Kits/FidelityFX/api/include/vk/ffx_api_vk.h"
#include "Kits/FidelityFX/upscalers/include/ffx_upscale.h"
#include "Kits/FidelityFX/framegeneration/include/ffx_framegeneration.h"

Status kv_probe_v1(const Host* host, Effect effect, char* details, uint32_t length) noexcept {
    Report info(details, length);
    if (!host->device) return Unavailable;
    try {
        Module sdk(*host, L"amd_fidelityfx_loader_vk.dll");
        auto query = sdk.symbol<PfnFfxQuery>("ffxQuery");
        if (!query) return info.result(Failed, "FidelityFX loader unavailable (%lu)", GetLastError());
        VkDeviceContext context{host->device, host->gpu, host->getDeviceProc};
        uint64_t count = 0;
        ffxQueryDescGetVersions versions{};
        versions.header.type = FFX_API_QUERY_DESC_TYPE_GET_VERSIONS;
        versions.createDescType = effect == Reconstruction ? FFX_API_CREATE_CONTEXT_DESC_TYPE_UPSCALE
                                                          : FFX_API_CREATE_CONTEXT_DESC_TYPE_FRAMEGENERATION;
        versions.device = &context;
        versions.outputCount = &count;
        auto result = query(nullptr, &versions.header);
        if (result != FFX_API_RETURN_OK)
            return info.result(result == FFX_API_RETURN_NO_PROVIDER ? Unsupported : Failed,
                               "ffxQuery returned %u", unsigned(result));
        return info.result(count ? Found : Unsupported, "%llu Vulkan provider(s)", count);
    } catch (...) {
        return info.result(Failed, "FidelityFX discovery failed");
    }
}

#include "effect.hpp"
#include <atomic>
#include <algorithm>
#include <vector>

namespace {
// FFX exposes a per-backend Vulkan dispatch table. Only override pool
// allocation in this backend, never the application's Vulkan entry points.
// Some drivers eagerly back the full descriptor reserve (millions of
// descriptors for the interpolation context). If that reserve is rejected,
// preserve maxSets, the descriptor types and flags and retry a smaller pool.
std::atomic<PFN_vkGetDeviceProcAddr> loader{};

VKAPI_ATTR VkResult VKAPI_CALL createPool(VkDevice device, const VkDescriptorPoolCreateInfo* request,
                                          const VkAllocationCallbacks* allocator, VkDescriptorPool* pool) {
    auto create = reinterpret_cast<PFN_vkCreateDescriptorPool>(loader.load()(device,"vkCreateDescriptorPool"));
    auto info = *request;
    VkResult rc = create(device,&info,allocator,pool);
    if (rc != VK_ERROR_OUT_OF_HOST_MEMORY && rc != VK_ERROR_OUT_OF_DEVICE_MEMORY) return rc;
    try {
        std::vector<VkDescriptorPoolSize> sizes(info.pPoolSizes, info.pPoolSizes+info.poolSizeCount);
        info.pPoolSizes = sizes.data();
        while (rc == VK_ERROR_OUT_OF_HOST_MEMORY || rc == VK_ERROR_OUT_OF_DEVICE_MEMORY) {
            bool changed = false;
            for (auto& entry : sizes) {
                if (entry.descriptorCount <= info.maxSets) continue;
                entry.descriptorCount = std::max(info.maxSets,entry.descriptorCount/2);
                changed = true;
            }
            if (!changed) break;
            rc = create(device,&info,allocator,pool);
        }
    } catch (const std::bad_alloc&) { return VK_ERROR_OUT_OF_HOST_MEMORY; }
    return rc;
}

VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL providerProc(VkDevice device, const char* name) {
    if (std::strcmp(name,"vkCreateDescriptorPool") == 0)
        return reinterpret_cast<PFN_vkVoidFunction>(createPool);
    return loader.load()(device,name);
}

class FidelityFX final : public Session {
    Module sdk;
    ffxContext context{};
    PfnFfxDestroyContext destroy;
    PfnFfxDispatch dispatch;
    PfnFfxConfigure configure;

    FfxApiResource resource(Texture texture, VkFormat format, bool full = false) const {
        VkImageCreateInfo spec{};
        spec.sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO;
        spec.imageType = VK_IMAGE_TYPE_2D;
        spec.format = format;
        spec.extent = {full ? cfg.width : cfg.renderWidth, full ? cfg.height : cfg.renderHeight, 1};
        spec.mipLevels = spec.arrayLayers = 1;
        spec.samples = VK_SAMPLE_COUNT_1_BIT;
        spec.usage = VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
        return ffxApiGetResourceVK(texture.image, ffxApiGetImageResourceDescriptionVK(texture.image, spec, 0),
                                   FFX_API_RESOURCE_STATE_UNORDERED_ACCESS);
    }

    template<class T> void camera(T& pass, const Frame& f) const {
        pass.commandList = f.cmd;
        pass.depth = resource(f.depth, VK_FORMAT_R32_SFLOAT);
        pass.motionVectors = resource(f.motion, VK_FORMAT_R16G16_SFLOAT);
        pass.jitterOffset = { f.jitterX, f.jitterY };
        pass.motionVectorScale = { 1, 1 };
        pass.renderSize = { cfg.renderWidth, cfg.renderHeight };
        pass.reset = f.reset != 0;
        pass.frameTimeDelta = f.milliseconds;
        pass.cameraNear = f.nearPlane;
        pass.cameraFar = f.farPlane;
        pass.cameraFovAngleVertical = f.fov;
        pass.viewSpaceToMetersFactor = 1;
    }

public:
    FidelityFX(const Host& host, Config config) : Session(config), sdk(host, L"amd_fidelityfx_loader_vk.dll"),
            destroy(sdk.symbol<PfnFfxDestroyContext>("ffxDestroyContext")),
            dispatch(sdk.symbol<PfnFfxDispatch>("ffxDispatch")),
            configure(sdk.symbol<PfnFfxConfigure>("ffxConfigure")) {}
    ~FidelityFX() override { if (context) destroy(&context, nullptr); }

    int32_t init(const Host& host) override {
        auto create = sdk.symbol<PfnFfxCreateContext>("ffxCreateContext");
        auto query = sdk.symbol<PfnFfxQuery>("ffxQuery");
        if (!create || !destroy || !dispatch || !query || !configure) return -1;
        ffxCreateBackendVKDesc backend{};
        backend.header.type = FFX_API_CREATE_CONTEXT_DESC_TYPE_BACKEND_VK;
        PFN_vkGetDeviceProcAddr current = nullptr;
        loader.compare_exchange_strong(current,host.getDeviceProc);
        backend.deviceContext = {host.device, host.gpu, loader.load() == host.getDeviceProc ? providerProc : host.getDeviceProc};
        if (cfg.effect == Reconstruction) {
            ffxQueryDescUpscaleGetRenderResolutionFromQualityMode resolution{};
            resolution.header.type = FFX_API_QUERY_DESC_TYPE_UPSCALE_GETRENDERRESOLUTIONFROMQUALITYMODE;
            resolution.displayWidth = cfg.width;
            resolution.displayHeight = cfg.height;
            resolution.qualityMode = cfg.quality;
            resolution.pOutRenderWidth = &cfg.renderWidth;
            resolution.pOutRenderHeight = &cfg.renderHeight;
            auto rc = query(nullptr, &resolution.header);
            if (rc) return rc;
            ffxCreateContextDescUpscale desc{};
            desc.header = {FFX_API_CREATE_CONTEXT_DESC_TYPE_UPSCALE, &backend.header};
            desc.flags = FFX_UPSCALE_ENABLE_HIGH_DYNAMIC_RANGE | FFX_UPSCALE_ENABLE_DEPTH_INVERTED
                       | FFX_UPSCALE_ENABLE_AUTO_EXPOSURE;
            desc.maxRenderSize = {cfg.renderWidth, cfg.renderHeight};
            desc.maxUpscaleSize = {cfg.width, cfg.height};
            return create(&context, &desc.header, nullptr);
        }
        ffxCreateContextDescFrameGenerationVersion version{};
        version.header = {FFX_API_CREATE_CONTEXT_DESC_TYPE_FRAMEGENERATION_VERSION, &backend.header};
        version.version = FFX_FRAMEGENERATION_VERSION;
        ffxCreateContextDescFrameGeneration desc{};
        desc.header = {FFX_API_CREATE_CONTEXT_DESC_TYPE_FRAMEGENERATION, &version.header};
        desc.flags = FFX_FRAMEGENERATION_ENABLE_DEPTH_INVERTED;
        desc.maxRenderSize = {cfg.renderWidth, cfg.renderHeight};
        desc.displaySize = {cfg.width, cfg.height};
        desc.backBufferFormat = FFX_API_SURFACE_FORMAT_R8G8B8A8_UNORM;
        return create(&context, &desc.header, nullptr);
    }

    int32_t record(const Frame& f) override {
        if (cfg.effect == Reconstruction) {
            ffxDispatchDescUpscale pass{};
            pass.header.type = FFX_API_DISPATCH_DESC_TYPE_UPSCALE;
            camera(pass, f);
            pass.color = resource(f.color, VK_FORMAT_R16G16B16A16_SFLOAT);
            pass.reactive = resource(f.reactive, VK_FORMAT_R8_UNORM);
            pass.output = resource(f.output, VK_FORMAT_R16G16B16A16_SFLOAT, true);
            pass.upscaleSize = {cfg.width, cfg.height};
            pass.preExposure = 1;
            return dispatch(&context, &pass.header);
        }

        ffxConfigureDescFrameGeneration config{};
        config.header.type = FFX_API_CONFIGURE_DESC_TYPE_FRAMEGENERATION;
        config.frameGenerationEnabled = true;
        config.flags = FFX_FRAMEGENERATION_FLAG_NO_SWAPCHAIN_CONTEXT_NOTIFY;
        config.generationRect = {0, 0, int(cfg.width), int(cfg.height)};
        config.frameID = f.sequence;
        auto result = configure(&context, &config.header);
        if (result) return result;
        ffxDispatchDescFrameGenerationPrepareV2 prepare{};
        prepare.header.type = FFX_API_DISPATCH_DESC_TYPE_FRAMEGENERATION_PREPARE_V2;
        camera(prepare, f);
        prepare.frameID = f.sequence;
        std::memcpy(prepare.cameraPosition, f.position, sizeof(f.position));
        std::memcpy(prepare.cameraUp, f.up, sizeof(f.up));
        std::memcpy(prepare.cameraRight, f.right, sizeof(f.right));
        std::memcpy(prepare.cameraForward, f.forward, sizeof(f.forward));
        result = dispatch(&context, &prepare.header);
        if (result) return result;
        ffxDispatchDescFrameGeneration interpolate{};
        interpolate.header.type = FFX_API_DISPATCH_DESC_TYPE_FRAMEGENERATION;
        interpolate.frameID = f.sequence;
        interpolate.commandList = f.cmd;
        // Preserve the game's full SDR precision for FFX input and history.
        // Only the interpolation UAV has a three-component SPIR-V store.
        interpolate.presentColor = resource(f.color, VK_FORMAT_R8G8B8A8_UNORM, true);
        interpolate.outputs[0] = resource(f.output, VK_FORMAT_B10G11R11_UFLOAT_PACK32, true);
        interpolate.numGeneratedFrames = 1;
        interpolate.reset = f.reset != 0;
        interpolate.backbufferTransferFunction = FFX_API_BACKBUFFER_TRANSFER_FUNCTION_SRGB;
        interpolate.minMaxLuminance[1] = 80;
        interpolate.generationRect = config.generationRect;
        return dispatch(&context, &interpolate.header);
    }
};
}

static std::unique_ptr<Session> makeSession(const Host& host, const Config& cfg) {
    return std::make_unique<FidelityFX>(host, cfg);
}
