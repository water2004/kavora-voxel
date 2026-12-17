// Kavora's optical scene. Only the builders can write the persistent tables.
#include "api/world.glsl"
const uint KV_UNKNOWN = 0u, KV_AIR = 1u, KV_SOLID = 2u, KV_WATER = 3u,
           KV_LEAVES = 4u, KV_GLASS = 5u, KV_PARTIAL = 6u, KV_THIN = 7u;

struct Optical {
    uvec4 info;     // radiance tint, face tints, orientation/flags/emission, diffuse
    uvec4 uv[3];
    uvec4 detail;   // cell properties, cutout count, side overlay UV
    uvec4 shape;    // outline range, offset limits
};
#ifndef BUILD_MODELS
#define MODEL_ACCESS readonly
#else
#define MODEL_ACCESS
#endif
layout(std430,binding=128) MODEL_ACCESS buffer Models { Optical palette[]; };
layout(std430,binding=129) MODEL_ACCESS buffer Sheets { uint sheetRefs[]; };

#ifndef BUILD_INDEX
#define INDEX_ACCESS readonly
#else
#define INDEX_ACCESS
#endif
layout(std430,binding=130) INDEX_ACCESS buffer CellIndex { uint opticalCells[]; };
layout(std430,binding=116) INDEX_ACCESS buffer SectionIndex {
    int bricks[KV_PAGE_COUNT*64];
    uvec2 pointSources[KV_PAGE_COUNT*64];
    uint hasPanels[KV_PAGE_COUNT];
};
#ifndef BUILD_PANELS
#define PANEL_ACCESS readonly
#else
#define PANEL_ACCESS
#endif
layout(std430,binding=117) PANEL_ACCESS buffer AreaSources { uint patches[KV_PAGE_COUNT*17]; };

int worldBrick(ivec3 p) {
    return (worldPage(p)<<6) | ((p.x>>2)&3) | (p.z&12) | ((p.y&12)<<2);
}
// Keep skylight live. Its updates do not require a spatial rebuild.
uvec2 worldLoad(ivec3 p) {
    if (!worldContains(p)) return uvec2(0);
    int i=worldCellIndex(p);
    uvec2 v=worldCells[i];
    return uvec2(v.x,(v.y&0xfffe0000u)|opticalCells[i]);
}
const uint HAS_SHEETS=256u, AREA_LIGHT=512u;
bool worldHasSheets(uvec2 v) { return (v.y&HAS_SHEETS)!=0u; }
bool worldAreaSource(uvec2 v) { return (v.y&AREA_LIGHT)!=0u; }
uvec2 worldSample(uint kind,uint model,uint emission) {
    return uvec2(model,kind|(emission<<10u));
}
uint worldKind(uvec2 v) { return v.y&255u; }
bool worldLoaded(uvec2 v) { return worldKind(v)!=KV_UNKNOWN; }
uint worldModel(uvec2 v) { return v.x; }
float worldEmission(uvec2 v) { return float((v.y>>10)&15u)/15.; }
uint modelBoxCount(uint id) { return palette[id].shape.y; }
void modelBox(uint id,uint i,out vec3 lo,out vec3 hi) {
    BlockBounds b=stateBounds(palette[id].shape.xy,i);
    lo=b.lo;
    hi=b.hi;
}
uvec2 modelFace(uint id,int face) {
    uvec4 pair = palette[id].uv[face>>1];
    return (face&1)==0 ? pair.xy : pair.zw;
}
uint modelOrientation(uint id,int face) { return (palette[id].info.z>>(4+face*3))&7u; }
bool modelTinted(uint id,int face) { return ((palette[id].info.y>>(24+face))&1u)!=0u; }
vec3 modelTint(uint id) { return unpackUnorm4x8(palette[id].info.x).rgb; }
uint modelEmission(uint id) { return palette[id].info.z>>28; }
bool modelLava(uint id) { return (palette[id].info.z&(1u<<26u))!=0u; }
float modelTopGrey(uint id) { return float(palette[id].info.x>>24)/255.; }
vec3 modelColorMultiplier(uint id) { return unpackUnorm4x8(palette[id].info.y).rgb; }
bool modelHasOverlay(uint id) { return (palette[id].info.z&(1u<<27u))!=0u; }
uvec2 modelOverlay(uint id) { return palette[id].detail.zw; }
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
int modelSheetCount(uint id) { return int(palette[id].detail.y); }
vec2 modelSheetOffsets(uint id) { return uintBitsToFloat(palette[id].shape.zw); }
struct ModelSheet { vec4 segment; vec2 height; bool tinted; vec2 a; vec2 b; };
ModelSheet modelSheet(uint id,int i) {
    uint ref=sheetRefs[worldStates[id].mesh.x/32u+uint(i)];
    uint q=stateQuad(id,ref>>2u);
    uint j=ref&3u;
    vec3 a=quadPosition(q,j), b=quadPosition(q,(j+1u)&3u), c=quadPosition(q,(j+2u)&3u);
    return ModelSheet(vec4(a.xz,b.xz),vec2(a.y,c.y),quadFace(q).z!=~0u,quadUv(q,j),quadUv(q,(j+2u)&3u));
}
vec3 worldTint(uvec2 v) { return modelTint(worldModel(v)); }
vec3 worldAlbedo(uvec2 v) { return unpackUnorm4x8(palette[worldModel(v)].info.w).rgb; }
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
