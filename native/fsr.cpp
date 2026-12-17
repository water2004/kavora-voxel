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
