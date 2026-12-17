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

#include "effect.hpp"
#include "include/nvsdk_ngx_helpers_vk.h"
#include "include/nvsdk_ngx_helpers.h"
#include "include/nvsdk_ngx_helpers_dlssg_vk.h"
#include <limits>
#include <mutex>
#include <unordered_map>

namespace {
// SR and FG share one NGX runtime for the lifetime of their device. An older
// session can still be referenced by a submitted frame during a resize.
std::mutex runtimeLock;
std::unordered_map<VkDevice, unsigned> references;

class Ngx final : public Session {
    VkDevice device{};
    NVSDK_NGX_Handle* feature{};
    NVSDK_NGX_Parameter* parameters{};
    NVSDK_NGX_PerfQuality_Value preset{};
    PFN_vkCmdPipelineBarrier barrier{};
    unsigned int maxGenerated = 1;

    NVSDK_NGX_Resource_VK image(Texture texture, VkFormat format, bool write = false, bool full = false) const {
        return NVSDK_NGX_Create_ImageView_Resource_VK(texture.view, texture.image, Texture::range, format,
                full ? cfg.width : cfg.renderWidth, full ? cfg.height : cfg.renderHeight, write);
    }

    NVSDK_NGX_Result create(VkCommandBuffer cmd) {
        if (cfg.effect == FrameGeneration) {
            NVSDK_NGX_DLSSG_Create_Params desc{};
            desc.Width = cfg.width;
            desc.Height = cfg.height;
            desc.RenderWidth = cfg.renderWidth;
            desc.RenderHeight = cfg.renderHeight;
            desc.NativeBackbufferFormat = VK_FORMAT_R8G8B8A8_UNORM;
            return NGX_VK_CREATE_DLSSG(cmd, 1, 1, &feature, parameters, &desc);
        }
        NVSDK_NGX_DLSS_Create_Params desc{};
        desc.Feature = {cfg.renderWidth, cfg.renderHeight, cfg.width, cfg.height, preset};
        desc.InFeatureCreateFlags = NVSDK_NGX_DLSS_Feature_Flags_IsHDR | NVSDK_NGX_DLSS_Feature_Flags_MVLowRes |
                NVSDK_NGX_DLSS_Feature_Flags_DepthInverted | NVSDK_NGX_DLSS_Feature_Flags_AutoExposure;
        return NGX_VULKAN_CREATE_DLSS_EXT1(device, cmd, 1, 1, &feature, parameters, &desc);
    }

public:
    explicit Ngx(Config config) : Session(config) {}
    ~Ngx() override {
        if (!device) return;
        std::lock_guard<std::mutex> lock(runtimeLock);
        if (feature) NVSDK_NGX_VULKAN_ReleaseFeature(feature);
        if (parameters) NVSDK_NGX_VULKAN_DestroyParameters(parameters);
        if (--references.at(device) == 0) {
            NVSDK_NGX_VULKAN_Shutdown1(device);
            references.erase(device);
        }
    }

    int32_t init(const Host& host) override {
        std::lock_guard<std::mutex> lock(runtimeLock);
        auto& count = references[host.device];
        if (count == 0) {
            NVSDK_NGX_FeatureCommonInfo common{};
            common.PathListInfo = {&host.directory, 1};
            auto rc = NVSDK_NGX_VULKAN_Init_with_ProjectID(
                    "ba614993-ebf7-4ec1-8353-4dfd5186421b", NVSDK_NGX_ENGINE_TYPE_CUSTOM,
                    KV_ENGINE_VERSION, host.directory, host.instance, host.gpu, host.device,
                    nullptr, nullptr, &common);
            if (NVSDK_NGX_FAILED(rc)) { references.erase(host.device); return rc; }
        }
        ++count;
        device = host.device;
        barrier = reinterpret_cast<PFN_vkCmdPipelineBarrier>(host.getDeviceProc(device, "vkCmdPipelineBarrier"));
        auto rc = NVSDK_NGX_VULKAN_GetCapabilityParameters(&parameters);
        if (NVSDK_NGX_FAILED(rc)) return rc;
        int supported = 0;
        rc = parameters->Get(cfg.effect == FrameGeneration ? NVSDK_NGX_Parameter_FrameGeneration_Available :
                NVSDK_NGX_Parameter_SuperSampling_Available, &supported);
        if (NVSDK_NGX_FAILED(rc) || !supported) return NVSDK_NGX_Result_FAIL_FeatureNotSupported;
        if (cfg.effect == FrameGeneration) {
            unsigned int frames = 0;
            if (NVSDK_NGX_SUCCEED(parameters->Get(NVSDK_NGX_DLSSG_Parameter_MultiFrameCountMax, &frames)) && frames)
                maxGenerated = frames;
        } else {
            static constexpr NVSDK_NGX_PerfQuality_Value modes[] = {NVSDK_NGX_PerfQuality_Value_DLAA,
                    NVSDK_NGX_PerfQuality_Value_MaxQuality, NVSDK_NGX_PerfQuality_Value_Balanced,
                    NVSDK_NGX_PerfQuality_Value_MaxPerf, NVSDK_NGX_PerfQuality_Value_UltraPerformance};
            if (cfg.quality >= std::size(modes)) return -1;
            preset = modes[cfg.quality];
            unsigned maxW, maxH, minW, minH;
            float sharpness;
            rc = NGX_DLSS_GET_OPTIMAL_SETTINGS(parameters, cfg.width, cfg.height, preset,
                    &cfg.renderWidth, &cfg.renderHeight, &maxW, &maxH, &minW, &minH, &sharpness);
            if (NVSDK_NGX_FAILED(rc)) return rc;
        }
        return 0;
    }

    int32_t prepare(VkCommandBuffer commands) override {
        auto result = create(commands);
        return NVSDK_NGX_FAILED(result) ? int32_t(result) : 0;
    }

    unsigned int capacity() const { return maxGenerated; }

    int32_t record(const Frame& f) override { return evaluate(f, 1, 1); }

    int32_t evaluate(const Frame& f, unsigned int count, unsigned int index) {
        if (!index || index > count || count > maxGenerated) return -1;
        auto depth = image(f.depth, VK_FORMAT_R32_SFLOAT);
        auto motion = image(f.motion, VK_FORMAT_R16G16_SFLOAT);
        bool sr = cfg.effect == Reconstruction;
        auto format = sr ? VK_FORMAT_R16G16B16A16_SFLOAT : VK_FORMAT_R8G8B8A8_UNORM;
        auto in = image(f.color, format, false, !sr);
        auto out = image(f.output, format, true, true);
        NVSDK_NGX_Result rc;
        inputs(barrier, f, true, sr);
        if (sr) {
            auto mask = image(f.reactive, VK_FORMAT_R8_UNORM);
            NVSDK_NGX_VK_DLSS_Eval_Params pass{};
            pass.Feature.pInColor = &in;
            pass.Feature.pInOutput = &out;
            pass.pInDepth = &depth;
            pass.pInMotionVectors = &motion;
            pass.pInBiasCurrentColorMask = &mask;
            pass.InRenderSubrectDimensions = {cfg.renderWidth, cfg.renderHeight};
            pass.InReset = f.reset;
            pass.InJitterOffsetX = f.jitterX;
            pass.InJitterOffsetY = f.jitterY;
            pass.InMVScaleX = pass.InMVScaleY = pass.InPreExposure = 1;
            pass.InFrameTimeDeltaInMsec = f.milliseconds;
            rc = NGX_VULKAN_EVALUATE_DLSS_EXT(f.cmd, feature, parameters, &pass);
        } else {
            NVSDK_NGX_VK_DLSSG_Eval_Params pass{};
            pass.pBackbuffer = &in;
            pass.pOutputInterpFrame = &out;
            pass.pMVecs = &motion;
            pass.pDepth = &depth;
            NVSDK_NGX_DLSSG_Opt_Eval_Params constants{};
            std::memcpy(constants.cameraViewToClip, f.projection, sizeof(f.projection));
            std::memcpy(constants.clipToCameraView, f.inverseProjection, sizeof(f.inverseProjection));
            std::memcpy(constants.clipToPrevClip, f.clipToPrev, sizeof(f.clipToPrev));
            std::memcpy(constants.prevClipToClip, f.prevToClip, sizeof(f.prevToClip));
            for (int i = 0; i < 4; ++i) constants.clipToLensClip[i][i] = 1;
            std::memcpy(constants.cameraPos, f.position, sizeof(f.position));
            std::memcpy(constants.cameraUp, f.up, sizeof(f.up));
            std::memcpy(constants.cameraRight, f.right, sizeof(f.right));
            std::memcpy(constants.cameraFwd, f.forward, sizeof(f.forward));
            constants.cameraNear = f.nearPlane;
            constants.cameraFar = f.farPlane;
            constants.cameraFOV = f.fov;
            constants.cameraAspectRatio = float(cfg.width) / cfg.height;
            constants.jitterOffset[0] = f.jitterX;
            constants.jitterOffset[1] = f.jitterY;
            // Direct NGX DLSS-G uses the same render-pixel vectors as SR.
            // Normalizing them again suppresses camera motion during turns.
            constants.mvecScale[0] = constants.mvecScale[1] = 1.0f;
            constants.cameraMotionIncluded = constants.depthInverted = true;
            constants.motionVectorsInvalidValue = std::numeric_limits<float>::max();
            constants.reset = f.reset != 0;
            constants.multiFrameCount = count;
            constants.multiFrameIndex = index;
            rc = NGX_VK_EVALUATE_DLSSG(f.cmd, feature, parameters, &pass, &constants);
        }
        inputs(barrier, f, false, sr);
        return NVSDK_NGX_FAILED(rc) ? int32_t(rc) : 0;
    }
};
}

static std::unique_ptr<Session> makeSession(const Host&, const Config& cfg) {
    return std::make_unique<Ngx>(cfg);
}

// Optional indexed interpolation ABI. Query after creation of the logical
// device, without creating a resolution-dependent feature or submitting work.
extern "C" __declspec(dllexport) uint32_t kv_max_generated_v1(const Host* host) noexcept {
    try {
        Ngx query(Config{FrameGeneration});
        return query.init(*host) == 0 ? query.capacity() : 0;
    } catch (...) { return 0; }
}

extern "C" __declspec(dllexport) int32_t kv_interpolate_v1(Session* session, const Frame* frame,
        uint32_t count, uint32_t index) noexcept {
    try {
        if (session->cfg.effect != FrameGeneration) return -1;
        return static_cast<Ngx*>(session)->evaluate(*frame, count, index);
    } catch (...) { return -1; }
}
