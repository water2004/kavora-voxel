#pragma once
#include "probe.hpp"
#include <cstddef>
#include <cstring>
#include <memory>

// Match NativeEffect. SDKs receive top-left, scene-linear FP16 for SR, sRGB
// display values for FG, reverse Z and unjittered current->previous motion in pixels.
struct Config {
    Effect effect;
    uint32_t quality, width, height, renderWidth, renderHeight;
};
struct Texture {
    VkImage image;
    VkImageView view;
    static constexpr VkImageSubresourceRange range{VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
};
struct Frame {
    VkCommandBuffer cmd;
    uint64_t sequence;
    uint32_t reset;
    float milliseconds, jitterX, jitterY, nearPlane, farPlane, fov;
    float position[3], up[3], right[3], forward[3];
    float projection[16], inverseProjection[16], clipToPrev[16], prevToClip[16];
    Texture color, depth, motion, reactive, output;
};
static_assert(sizeof(Config) == 24 && sizeof(Texture) == 16);
static_assert(offsetof(Frame, color) == 352 && sizeof(Frame) == 432);

struct Session {
    Config cfg;
    explicit Session(const Config& config) : cfg(config) {}
    virtual ~Session() = default;
    virtual int32_t init(const Host& host) = 0;
    virtual int32_t prepare(VkCommandBuffer) { return 0; }
    // Called on the queue-owning render thread after worker compilation.
    virtual int32_t activate() { return 0; }
    virtual int32_t record(const Frame& frame) = 0;

    // XeSS and NGX read inputs as SRVs. Restore the engine's GENERAL convention
    // before returning control, including when a provider declines a frame.
    static void inputs(PFN_vkCmdPipelineBarrier barrier, const Frame& f, bool begin, bool mask) {
        VkImageMemoryBarrier images[4]{};
        VkImage sources[]{f.color.image, f.depth.image, f.motion.image, f.reactive.image};
        uint32_t count = mask ? 4 : 3;
        for (uint32_t i = 0; i < count; ++i) {
            auto& b = images[i];
            b.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
            b.image = sources[i];
            b.srcQueueFamilyIndex = b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
            b.subresourceRange = Texture::range;
            b.oldLayout = begin ? VK_IMAGE_LAYOUT_GENERAL : VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
            b.newLayout = begin ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL : VK_IMAGE_LAYOUT_GENERAL;
            b.srcAccessMask = begin ? VK_ACCESS_MEMORY_WRITE_BIT : VK_ACCESS_SHADER_READ_BIT;
            b.dstAccessMask = begin ? VK_ACCESS_SHADER_READ_BIT : VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT;
        }
        barrier(f.cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                0, 0, nullptr, 0, nullptr, count, images);
    }
};

static std::unique_ptr<Session> makeSession(const Host&, const Config&);

extern "C" __declspec(dllexport) int32_t kv_prepare_v1(const Host* host, Config* config, VkCommandBuffer commands, Session** output) noexcept {
    try {
        auto session = makeSession(*host, *config);
        if (!session) return -1;
        int32_t status = session->init(*host);
        if (!status) status = session->prepare(commands);
        if (status) return status;
        *config = session->cfg;
        *output = session.release();
        return 0;
    } catch (...) { return -1; }
}
extern "C" __declspec(dllexport) int32_t kv_activate_v1(Session* session) noexcept {
    try { return session->activate(); } catch (...) { return -1; }
}
extern "C" __declspec(dllexport) int32_t kv_record_v1(Session* session, const Frame* frame) noexcept {
    try { return session->record(*frame); } catch (...) { return -1; }
}
extern "C" __declspec(dllexport) void kv_destroy_v1(Session* session) noexcept {
    delete session;
}
