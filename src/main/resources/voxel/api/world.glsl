#ifndef KV_WORLD
#define KV_WORLD
#include "api/voxels.glsl"

// Integer coordinates relative to the camera block's originFrame.xyz.
// World axes, no view transform or jitter. Unknown cells are not loaded air.
const ivec3 worldExtent = ivec3(128,64,128);
const uint KV_UNKNOWN = 0u, KV_AIR = 1u, KV_SOLID = 2u, KV_WATER = 3u,
           KV_LEAVES = 4u, KV_GLASS = 5u, KV_PARTIAL = 6u, KV_THIN = 7u;

bool worldContains(ivec3 p) { return all(lessThan(uvec3(p),uvec3(worldExtent))); }
ivec3 worldSlot(ivec3 p) { return (p+originFrame.xyz)&(worldExtent-1); }
int worldPage(ivec3 p) {
    ivec3 q = worldSlot(p)>>4;
    return q.x+8*q.z+64*q.y;
}
int worldBrick(ivec3 p) {
    return (worldPage(p)<<6) | ((p.x>>2)&3) | (p.z&12) | ((p.y&12)<<2);
}
uvec2 worldLoad(ivec3 p) {
    if (!worldContains(p)) return uvec2(0);
    return cells[(worldPage(p)<<12) | (p.x&15) | ((p.z&15)<<4) | ((p.y&15)<<8)];
}
uint worldKind(uvec2 v) { return v.x>>24; }
bool worldLoaded(uvec2 v) { return worldKind(v)!=KV_UNKNOWN; }
uint worldModel(uvec2 v) { return v.x&32767u; }
float worldSkyLight(uvec2 v) { return float(v.y>>28)/15.; }
float worldEmission(uvec2 v) { return float((v.y>>24)&15u)/15.; }
vec3 worldTint(uvec2 v) { return unpackUnorm4x8(palette[worldModel(v)].info.x).rgb; }
vec3 worldAlbedo(uvec2 v) { return unpackUnorm4x8(palette[worldModel(v)].info.w).rgb; }
uvec2 worldPointMask(ivec3 p) {
    return worldContains(p) ? pointSources[worldBrick(p)] : uvec2(0);
}
// Takes the position of any block in the section, including empty sections.
uint worldSectionRevision(ivec3 p) {
    return worldContains(p) ? sectionRevision[worldPage(p)] : 0u;
}
#endif
