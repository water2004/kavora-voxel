#ifndef KV_WORLD
#define KV_WORLD
#include "api/voxels.glsl"

// Integer coordinates relative to the section-aligned window viewOrigin.xyz.
// World axes, no view transform or jitter. Unknown cells are not loaded air.
const uint KV_UNKNOWN = 0u, KV_AIR = 1u, KV_SOLID = 2u, KV_WATER = 3u,
           KV_LEAVES = 4u, KV_GLASS = 5u, KV_PARTIAL = 6u, KV_THIN = 7u;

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
int worldBrick(ivec3 p) {
    return (worldPage(p)<<6) | ((p.x>>2)&3) | (p.z&12) | ((p.y&12)<<2);
}
#endif
#ifdef KV_INPUT_WORLD_CELLS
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
    return worldWrap(worldPagePosition(int(changedSectionSlots[i]))*16-viewOrigin.xyz);
}
bool worldSectionResident(ivec3 p) { return (worldLoad(p).x>>24)!=KV_UNKNOWN; }
bool worldSectionChanged(ivec3 p,uint previous) { return worldSectionRevision(p)!=previous; }
#endif
const uint KV_DRY = 1u, KV_SWAMP = 2u, KV_LUSH = 3u, KV_RIVER = 4u,
           KV_WOODLAND = 5u, KV_OCEAN = 6u, KV_NETHER = 8u, KV_SOUL_VALLEY = 9u,
           KV_CRIMSON = 10u, KV_WARPED = 11u, KV_BASALT = 12u;
uint worldClimate(uvec2 v) { return (v.x>>17)&127u; }
bool worldHasSheets(uvec2 v) { return (v.x&0x10000u)!=0u; }
bool worldAreaSource(uvec2 v) { return (v.x&0x8000u)!=0u; }
// Assemble a sample from a coarser representation without inventing skylight.
uvec2 worldSample(uint kind,uint model,uint emission) {
    return uvec2((kind<<24)|model,emission<<24);
}
uint worldKind(uvec2 v) { return v.x>>24; }
bool worldLoaded(uvec2 v) { return worldKind(v)!=KV_UNKNOWN; }
uint worldModel(uvec2 v) { return v.x&32767u; }
float worldSkyLight(uvec2 v) { return float(v.y>>28)/15.; }
float worldEmission(uvec2 v) { return float((v.y>>24)&15u)/15.; }
#ifdef KV_INPUT_WORLD_MODELS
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
float modelTopGrey(uint id) { return float(palette[id].info.x>>24)/255.; }
vec3 modelColorMultiplier(uint id) { return unpackUnorm4x8(palette[id].info.y).rgb; }
bool modelHasOverlay(uint id) { return (palette[id].info.z&(1u<<27u))!=0u; }
uvec2 modelOverlay(uint id) { return palette[id].boxes[0].xy; }
// The medium flag has different meanings for a water and a glass sample.
bool modelWaterSource(uint id) { return (palette[id].info.z&(1u<<25))!=0u; }
bool modelClearGlass(uint id) { return (palette[id].info.z&(1u<<25))!=0u; }
uint modelGlowGroup(uint id,int face) {
    uint info = palette[id].info.w>>24;
    return (info&(1u<<face))!=0u ? info>>6 : 0u;
}
uint modelEmitterKind(uint id) {
    uint shape = palette[id].info.y>>30;
    return shape==2u ? KV_THIN : shape==1u ? KV_SOLID : KV_PARTIAL;
}
int modelSheetCount(uint id) { return int((palette[id].info.z>>22u)&7u); }
vec2 modelSheetOffsets(uint id) {
    return unpackUnorm4x8(palette[id].boxes[0].y&0x7fffffffu).zw*(255./240.);
}
struct ModelSheet { vec4 segment; vec2 height; bool tinted; };
ModelSheet modelSheet(uint id,int i) {
    uvec4 edges = palette[id].boxes[i>>1];
    uvec2 axis = (i&1)==0 ? edges.xy : edges.zw;
    return ModelSheet(unpackUnorm4x8(axis.x)*(255./240.),
            unpackUnorm4x8(axis.y).xy*(255./240.),(axis.y&0x80000000u)!=0u);
}
uint worldMaterial(uvec2 v) { return palette[worldModel(v)].material.x; }
float worldPower(uvec2 v) { return modelPower(worldModel(v)); }
#ifdef KV_ATTRIBUTE_COUNT
float modelAttribute(uint id,int column) {
    return modelAttributes[int(palette[id].material.z)*KV_MATERIAL_STRIDE+column];
}
float worldAttribute(uvec2 v,int column) { return modelAttribute(worldModel(v),column); }
float worldFaceAttribute(uvec2 v,int face,int column) {
#if KV_MATERIAL_STRIDE > KV_ATTRIBUTE_COUNT
    column+=(1+face)*KV_ATTRIBUTE_COUNT;
#endif
    return worldAttribute(v,column);
}
#endif
float worldVanillaEmission(uvec2 v) { return float(palette[worldModel(v)].material.w)/15.; }
vec3 worldTint(uvec2 v) { return modelTint(worldModel(v)); }
vec3 worldAlbedo(uvec2 v) { return unpackUnorm4x8(palette[worldModel(v)].info.w).rgb; }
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
#ifdef KV_INPUT_WORLD_EMISSIVE_FACES
// Rectangles overlap several receiver sections. Select the receiver's list.
struct WorldArea { ivec3 origin; ivec2 size; uint face; };
int worldAreaList(ivec3 cell) {
    if (!worldContains(cell)) return -1;
    ivec3 section = cell>>4;
    return (patches.length()/KV_PAGE_COUNT)*worldPageIndex(section);
}
int worldAreaCount(int list) { return list<0 ? 0 : int(patches[list]); }
WorldArea worldArea(int list,int i) {
    uint word = patches[list+1+i];
    ivec3 base=worldPagePosition(list/(patches.length()/KV_PAGE_COUNT))*16;
    return WorldArea(base-32+ivec3((uvec3(word)>>uvec3(0,14,7))&127u),
                     ivec2((uvec2(word)>>uvec2(21,25))&15u)+1,word>>29u);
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
#ifdef KV_INPUT_WORLD_BRICKS
// 0..4 flat water layers or -1 if this brick needs per-cell traversal.
int worldFlatLayers(ivec3 p,bool includeSheets) {
    if (!worldContains(p)) return -1;
    int layers = bricks[worldBrick(p)];
    if (!includeSheets) layers &= ~8;
    return uint(layers)<=4u ? layers : -1;
}
ivec3 worldTakePoint(inout uvec2 mask,ivec3 p) {
    return (p&~3)+worldOffset4(worldTakeBit(mask));
}
uvec2 worldPointMask(ivec3 p) {
    return worldContains(p) ? pointSources[worldBrick(p)] : uvec2(0);
}
#endif
#endif
