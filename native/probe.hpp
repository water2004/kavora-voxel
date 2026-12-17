#pragma once

#include <windows.h>
#include <vulkan/vulkan.h>
#include <cstdint>
#include <cstdio>
#include <string>
#include <string_view>

// Versioned C ABI. All handles and pointers are borrowed from the render thread
// for one call. Providers neither create devices nor retain any renderer state.
struct Host {
    VkInstance instance;
    VkPhysicalDevice gpu;
    VkDevice device;
    PFN_vkGetDeviceProcAddr getDeviceProc;
    const wchar_t* directory;
    const char* instanceExtensions;
    const char* deviceExtensions;
    uint64_t apiVersion;
};
static_assert(sizeof(Host) == 7 * sizeof(void*) + sizeof(uint64_t));

enum Effect : uint32_t { Reconstruction = 1, FrameGeneration = 2 };
enum Status : int32_t { Found, Unsupported, NeedsExtensions, Unavailable, Failed, Requested };

extern "C" __declspec(dllexport) Status kv_probe_v1(const Host* host, Effect effect,
                                                    char* details, uint32_t length) noexcept;

class Report {
    char* text;
    uint32_t size;
public:
    Report(char* data, uint32_t length) : text(data), size(length) {}
    template<class... Args>
    Status result(Status status, const char* format, Args... args) const {
        int count = std::snprintf(text, size, format, args...);
        if (count < 0) return Failed;
        return unsigned(count) >= size ? Status(-count - 1) : status;
    }
};

class Module {
    HMODULE module;
public:
    Module(const Host& host, const wchar_t* file) {
        std::wstring path(host.directory);
        path += L"\\";
        path += file;
        module = LoadLibraryExW(path.c_str(), nullptr,
                LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_SYSTEM32);
    }
    Module(const Module&) = delete;
    Module& operator=(const Module&) = delete;
    ~Module() { if (module) FreeLibrary(module); }
    template<typename Function> Function symbol(const char* name) const {
        return module ? reinterpret_cast<Function>(GetProcAddress(module, name)) : nullptr;
    }
};

struct Requirements {
    // The pre-device pass returns requirements as one name per line.
    // At device creation the same code path validates the actual enabled set.
    std::string missing;
    std::string requested;
    void check(const char* enabled, const char* extension) {
        if (!enabled) {
            requested += extension;
            requested += '\n';
            return;
        }
        std::string entry = "\n";
        entry += extension;
        entry += '\n';
        if (std::string_view(enabled).find(entry) == std::string_view::npos) {
            if (!missing.empty()) missing += ", ";
            missing += extension;
        }
    }
    Status finish(Report info) const {
        if (!missing.empty()) return info.result(NeedsExtensions, "not enabled: %s", missing.c_str());
        if (!requested.empty()) return info.result(Requested, "%s", requested.c_str());
        return info.result(Found, "SDK query passed, requested features present");
    }
};
