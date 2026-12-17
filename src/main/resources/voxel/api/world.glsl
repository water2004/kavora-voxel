#ifndef KV_WORLD
#define KV_WORLD
#include "api/voxels.glsl"

// Integer coordinates relative to the section-aligned window viewOrigin.xyz.
// World axes, no view transform or jitter. Unknown cells are not loaded air.
#ifdef KV_SECTIONS
const ivec3 worldExtent = KV_SECTIONS*16;
bool worldContains(ivec3 p) { return all(lessThan(uvec3(p),uvec3(worldExtent))); }
// Unsigned remainders keep negative world coordinates portable across GLSL compilers.
ivec3 worldWrap(ivec3 q) {
    if (all(equal(worldExtent&(worldExtent-1),ivec3(0)))) return q&(worldExtent-1);
    uvec3 mag=uvec3(q^(q>>31))%uvec3(worldExtent);
    return mix(ivec3(mag),worldExtent-1-ivec3(mag),lessThan(q,ivec3(0)));
}
ivec3 worldSlot(ivec3 p) { return worldWrap(p+viewOrigin.xyz); }
int worldPageIndex(ivec3 q) { return q.x+KV_SECTIONS.x*(q.z+KV_SECTIONS.z*q.y); }
ivec3 worldPagePosition(int index) {
    return ivec3(index%KV_SECTIONS.x,index/(KV_SECTIONS.x*KV_SECTIONS.z),
                 (index/KV_SECTIONS.x)%KV_SECTIONS.z);
}
int worldPage(ivec3 p) { return worldPageIndex(worldSlot(p)>>4); }
#endif
#ifdef KV_INPUT_WORLD_CELLS
int worldCellIndex(ivec3 p) {
    return (worldPage(p)<<12) | (p.x&15) | ((p.z&15)<<4) | ((p.y&15)<<8);
}
uvec2 worldCell(ivec3 p) {
    return worldContains(p) ? worldCells[worldCellIndex(p)] : uvec2(0);
}
uint worldSectionRevision(ivec3 p) {
    return worldContains(p) ? sectionRevision[worldPage(p)] : 0u;
}
// Relative block origin of a changed section. Includes arrivals, recycled
// pages and removals. Dispatch against changedSections in graph expressions.
uint worldChangeCount() { return changedSectionCount; }
ivec3 worldChangedSection(uint i) {
    return worldWrap(worldPagePosition(int(changedSectionSlots[i]))*16-viewOrigin.xyz);
}
bool worldSectionResident(ivec3 p) { return (worldCell(p).y&1u)!=0u; }
bool worldSectionChanged(ivec3 p,uint previous) { return worldSectionRevision(p)!=previous; }
#endif
const uint KV_DRY = 1u, KV_SWAMP = 2u, KV_LUSH = 3u, KV_RIVER = 4u,
           KV_WOODLAND = 5u, KV_OCEAN = 6u, KV_NETHER = 8u, KV_SOUL_VALLEY = 9u,
           KV_CRIMSON = 10u, KV_WARPED = 11u, KV_BASALT = 12u;
bool worldResident(uvec2 cell) { return (cell.y&1u)!=0u; }
uint worldState(uvec2 cell) { return cell.x; }
uint worldClimate(uvec2 cell) { return (cell.y>>17)&127u; }
float worldSkyLight(uvec2 cell) { return float(cell.y>>28)/15.; }
float worldVanillaEmission(uvec2 cell) { return float((cell.y>>24)&15u)/15.; }
#ifdef KV_INPUT_WORLD_STATES
const uint STATE_AIR=1u, STATE_SOLID_RENDER=2u, STATE_DYNAMIC_SHAPE=4u,
           STATE_INVISIBLE=8u, STATE_WATER=16u, STATE_LAVA=32u,
           STATE_SOURCE=64u, STATE_FLUID_BLOCK=128u, STATE_BLOCK_ENTITY=256u;
bool stateHas(uint id,uint flags) { return (worldStates[id].identity.z&flags)!=0u; }
uint worldMaterial(uvec2 cell) { return worldStates[cell.x].rule.x; }
float modelPower(uint id) { return uintBitsToFloat(worldStates[id].rule.z); }
float worldPower(uvec2 cell) { return modelPower(cell.x); }
#ifdef KV_ATTRIBUTE_COUNT
float modelAttribute(uint id,int column) {
    return modelAttributes[int(worldStates[id].rule.w)*KV_MATERIAL_STRIDE+column];
}
float worldAttribute(uvec2 v,int column) { return modelAttribute(worldState(v),column); }
float worldFaceAttribute(uvec2 v,int face,int column) {
#if KV_MATERIAL_STRIDE > KV_ATTRIBUTE_COUNT
    column+=(1+face)*KV_ATTRIBUTE_COUNT;
#endif
    return worldAttribute(v,column);
}
#endif
#endif
#ifdef KV_INPUT_WORLD_GEOMETRY
// Canonical baked model, including culled and unculled faces. Dynamic
// shapes need world context and intentionally have no fabricated boxes.
vec3 geometryPosition(uint word) {
    return uintBitsToFloat(uvec3(geometryWords[word],geometryWords[word+1u],geometryWords[word+2u]));
}
uvec4 geometryData(uint word) {
    return uvec4(geometryWords[word],geometryWords[word+1u],geometryWords[word+2u],geometryWords[word+3u]);
}
struct BlockBounds { vec3 lo; vec3 hi; };
BlockBounds stateBounds(uvec2 range,uint i) {
    uint w=range.x+i*6u;
    return BlockBounds(geometryPosition(w),geometryPosition(w+3u));
}
uint stateQuad(uint id,uint i) { return worldStates[id].mesh.x+i*32u; }
vec3 quadPosition(uint q,uint i) { return geometryPosition(q+5u*i); }
vec2 quadUv(uint q,uint i) {
    uint w=q+5u*i;
    return uintBitsToFloat(uvec2(geometryWords[w+3u],geometryWords[w+4u]));
}
vec4 quadSprite(uint q) { return uintBitsToFloat(geometryData(q+20u)); }
uvec4 quadFace(uint q) { return geometryData(q+24u); } // normal, cull (6=none), tint index, RGB
uvec2 quadColor(uint q) { return geometryData(q+28u).xy; } // sprite mean, sprite group
#endif
// Consume a bit of a nonempty XZY occupancy mask.
int worldTakeBit(inout uvec2 mask) {
    int halfIndex = mask.x==0u ? 1 : 0;
    int k = 32*halfIndex+findLSB(mask[halfIndex]);
    mask[halfIndex] &= mask[halfIndex]-1u;
    return k;
}
ivec3 worldOffset4(int k) { return ivec3(k&3,k>>4,(k>>2)&3); }
#ifdef KV_INPUT_WORLD_PRECIPITATION
// First open cell and precipitation class. Keep columns outside the window dry.
ivec2 worldPrecipitation(ivec2 cell) {
    if (any(greaterThanEqual(uvec2(cell),uvec2(worldExtent.xz)))) return ivec2(0);
    ivec2 p = worldSlot(ivec3(cell.x,0,cell.y)).xz;
    int page = (p.x>>4)+KV_SECTIONS.x*(p.y>>4);
    int i = (page<<8)+(p.x&15)+((p.y&15)<<4);
    uint word = precipitation[i>>1] >> uint((i&1)*16);
    return ivec2(bitfieldExtract(int(word),0,14)-viewOrigin.y,(word>>14u)&3u);
}
#endif
#ifdef KV_INPUT_WORLD_EMITTERS
// Four-block coordinates relative to viewOrigin. Each XZY bit in a page
// identifies one nonempty source group, independent of its medium data.
const ivec3 worldBrickMin = (KV_SECTIONS/2-ivec3(16,8,16))*4;
const ivec3 worldBrickEnd = worldBrickMin+ivec3(128,64,128);
int worldEmitterPage(ivec3 section) {
    ivec3 p = section+(viewOrigin.xyz>>4);
    return (p.y&15) | ((p.x&31)<<4) | ((p.z&31)<<9);
}
uvec2 worldPointGroups(int page) { return emitterSections[page].points; }
uvec2 worldAreaGroups(int page) { return emitterSections[page].areas; }
// Inclusive XZY sub-volume of a 4x4x4 mask. Repeat four X bits in
// each row, and four Z rows in each 16-bit Y slice.
uvec2 worldMask4(ivec3 lo,ivec3 hi) {
    if (any(greaterThan(lo,hi)) || any(lessThan(hi,ivec3(0))) || any(greaterThan(lo,ivec3(3)))) return uvec2(0);
    lo = max(lo,ivec3(0));
    hi = min(hi,ivec3(3));
    uint x = 0x11111111u*((2u<<hi.x)-(1u<<lo.x));
    uint z = 0x00010001u*((16u<<(4*hi.z))-(1u<<(4*lo.z)));
    uint y = (2u<<hi.y)-(1u<<lo.y);
    uvec2 pair = uvec2(y,y>>2u);
    uvec2 lower = (pair&1u)*0x0000ffffu;
    uvec2 upper = ((pair>>1u)&1u)*0xffff0000u;
    return (lower|upper)&(x&z);
}
uint worldBrickSummary(int page,int k) { return emitterSections[page].summary[k]; }
uint worldBrickSummary(ivec3 q) {
    if (any(greaterThanEqual(uvec3(q-worldBrickMin),uvec3(worldBrickEnd-worldBrickMin)))) return 0u;
    return worldBrickSummary(worldEmitterPage(q>>2),(q.x&3) | ((q.z&3)<<2) | ((q.y&3)<<4));
}
uint brickModel(uint word) { return word&32767u; }
uint brickClimate(uint word) { return (word>>27)&7u; }
float brickCount(uint word) { return 1.+float((word>>21)&63u); }
bool brickHasArea(uint word) { return (word&(1u<<30))!=0u; }
bool brickSolid(uint word) { return (word&0x80000000u)!=0u; }
int brickSolidSamples(uint word) { return bitCount((word>>15u)&255u); }
vec2 brickAreaCoverage(uint word) { return vec2((uvec2(word)>>uvec2(15,18))&7u)/7.; }
vec3 brickPosition(uint word,bool volcanic) {
    if (volcanic && brickHasArea(word)) return vec3(2.);
    return vec3((uvec3(word)>>uvec3(15,19,17))&3u)+.5;
}
#endif
#endif
