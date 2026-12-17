#ifndef KV_WORLD
#define KV_WORLD
#include "api/voxels.glsl"

// Integer coordinates relative to the section-aligned window originFrame.xyz.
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
#ifdef KV_BIND_VOXELS
uvec2 worldLoad(ivec3 p) {
    if (!worldContains(p)) return uvec2(0);
    return cells[(worldPage(p)<<12) | (p.x&15) | ((p.z&15)<<4) | ((p.y&15)<<8)];
}
uint worldSectionRevision(ivec3 p) {
    return worldContains(p) ? sectionRevision[worldPage(p)] : 0u;
}
// Relative block origin of a changed section. Includes arrivals, recycled
// pages and removals. Dispatch against changedSections in graph expressions.
uint worldChangeCount() { return changedSectionCount; }
ivec3 worldChangedSection(uint i) {
    uint page = changedSectionSlots[i];
    ivec3 slotPos = ivec3(page&7u,page>>6,(page>>3)&7u);
    return (slotPos*16-originFrame.xyz)&(worldExtent-1);
}
bool worldSectionResident(ivec3 p) { return (worldLoad(p).x>>24)!=KV_UNKNOWN; }
bool worldSectionChanged(ivec3 p,uint previous) { return worldSectionRevision(p)!=previous; }
#endif
const uint KV_DRY = 1u, KV_SWAMP = 2u, KV_LUSH = 3u, KV_RIVER = 4u,
           KV_WOODLAND = 5u, KV_OCEAN = 6u, KV_NETHER = 8u, KV_SOUL_VALLEY = 9u,
           KV_CRIMSON = 10u, KV_WARPED = 11u, KV_BASALT = 12u;
uint worldClimate(uvec2 v) { return (v.x>>17)&127u; }
uint worldKind(uvec2 v) { return v.x>>24; }
bool worldLoaded(uvec2 v) { return worldKind(v)!=KV_UNKNOWN; }
uint worldModel(uvec2 v) { return v.x&32767u; }
float worldSkyLight(uvec2 v) { return float(v.y>>28)/15.; }
float worldEmission(uvec2 v) { return float((v.y>>24)&15u)/15.; }
#ifdef KV_BIND_BLOCK_MODELS
uint modelBoxCount(uint id) { return palette[id].info.z&15u; }
void modelBox(uint id,uint i,out vec3 lo,out vec3 hi) {
    uint bounds = palette[id].boxes[i>>2u][i&3u];
    lo = vec3((uvec3(bounds)>>uvec3(0,5,10))&31u)/16.;
    hi = vec3((uvec3(bounds)>>uvec3(15,20,25))&31u)/16.;
}
uvec2 modelFace(uint id,int face) {
    uvec4 pair = palette[id].uv[face>>1];
    return (face&1)==0 ? pair.xy : pair.zw;
}
uint modelOrientation(uint id,int face) { return (palette[id].info.z>>(4+face*3))&7u; }
bool modelTinted(uint id,int face) { return ((palette[id].info.y>>(24+face))&1u)!=0u; }
float modelPower(uint id) { return uintBitsToFloat(palette[id].material.y); }
vec3 modelTint(uint id) { return unpackUnorm4x8(palette[id].info.x).rgb; }
uint modelEmission(uint id) { return palette[id].info.z>>28; }
bool modelLava(uint id) { return (palette[id].info.z&(1u<<26u))!=0u; }
uint worldMaterial(uvec2 v) { return palette[worldModel(v)].material.x; }
float worldPower(uvec2 v) { return modelPower(worldModel(v)); }
float worldTransmission(uvec2 v) { return uintBitsToFloat(palette[worldModel(v)].material.z); }
float worldVanillaEmission(uvec2 v) { return float(palette[worldModel(v)].material.w)/15.; }
vec3 worldTint(uvec2 v) { return modelTint(worldModel(v)); }
vec3 worldAlbedo(uvec2 v) { return unpackUnorm4x8(palette[worldModel(v)].info.w).rgb; }
#endif
#ifdef KV_BIND_VOXEL_INDEX
// Consume one set bit. Position may be any block in the same brick.
ivec3 worldTakePoint(inout uvec2 mask,ivec3 p) {
    int halfIndex = mask.x==0u ? 1 : 0;
    int k = 32*halfIndex+findLSB(mask[halfIndex]);
    mask[halfIndex] &= mask[halfIndex]-1u;
    return (p&~3)+ivec3(k&3,k>>4,(k>>2)&3);
}
uvec2 worldPointMask(ivec3 p) {
    return worldContains(p) ? pointSources[worldBrick(p)] : uvec2(0);
}
#endif
#endif
