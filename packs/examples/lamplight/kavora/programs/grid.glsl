layout(local_size_x=8,local_size_y=8) in;
layout(std140,binding=KV_BIND_CAMERA) uniform Camera {
#include "api/camera.glsl"
};
#include "api/world.glsl"
#ifndef BUILD_GRID
#define ACCESS readonly
#else
#define ACCESS
#endif
// Eight half-block samples per cell. Four adjacent X cells share a word.
layout(std430,binding=7) ACCESS buffer Grid {
    uint occupancy[KV_PAGE_COUNT*1024];
    uvec2 sources[KV_PAGE_COUNT*64];
};
