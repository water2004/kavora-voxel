#ifndef KV_TERRAIN_VERTICES
#define KV_TERRAIN_VERTICES
// Position in section-local block units. The two 10-bit triples are the
// high and low halves of three U20 components, with an eight block guard.
vec3 terrainPosition(uvec2 words) {
    uvec3 hi=(uvec3(words.x)>>uvec3(0,10,20))&1023u;
    uvec3 lo=(uvec3(words.y)>>uvec3(0,10,20))&1023u;
    return vec3((hi<<10u)|lo)*(32./1048576.)-8.;
}
vec2 terrainUv(uint word) { return vec2((uvec2(word)>>uvec2(0,16))&32767u)/32768.; }
uvec2 terrainLight(uint word) { return (uvec2(word)>>uvec2(0,8))&255u; }
const uint TERRAIN_SOLID=0u, TERRAIN_CUTOUT=1u, TERRAIN_TRANSLUCENT=2u;

struct TerrainVertex {
    vec3 position;
    vec2 uv;
    vec4 color;
    uvec2 light;
    uint tag;
    uint material;
};
#ifdef KV_INPUT_TERRAIN_MESH
// Draw terrainSlots instances. Slots are frame-local, including padding at page ends.
layout(std430,binding=KV_INPUT_TERRAIN_MESH) readonly buffer ResidentTerrain {
    uint terrainWords[];
};
bool terrainQuad(uint slot,out ivec3 section,out uint layer) {
    uint page=(slot/64u)*1284u;
    section=ivec3(terrainWords[page],terrainWords[page+1u],terrainWords[page+2u]);
    uint meta=terrainWords[page+3u];
    layer=meta>>16u;
    return (slot%64u)<(meta&65535u);
}
TerrainVertex terrainVertex(uint slot,uint vertex) {
    uint w=(slot/64u)*1284u+4u+(slot%64u)*20u+vertex*5u;
    uint attr=terrainWords[w+4u];
    return TerrainVertex(terrainPosition(uvec2(terrainWords[w],terrainWords[w+1u])),terrainUv(terrainWords[w+3u]),
        unpackUnorm4x8(terrainWords[w+2u]),terrainLight(attr),(attr>>19u)&31u,(attr>>16u)&7u);
}
#endif

#ifdef KV_INPUT_TERRAIN_CHANGES
// Coalesced section replacements. meshGeneration changes invalidate all
// previous coordinates. Zero quads with present=true is an empty section.
layout(std430,binding=KV_INPUT_TERRAIN_CHANGES) readonly buffer TerrainChanges {
    uvec4 meshHeader; // section count, quad count, generation, reserved
    uint meshWords[];
};
struct MeshChange {
    ivec3 section;
    uint first;
    uvec3 layers;
    bool present;
};
MeshChange meshChange(uint i) {
    uint w=8u*i;
    return MeshChange(ivec3(meshWords[w],meshWords[w+1u],meshWords[w+2u]),meshWords[w+3u],
        uvec3(meshWords[w+4u],meshWords[w+5u],meshWords[w+6u]),meshWords[w+7u]!=0u);
}
uint meshLayer(MeshChange change,uint localQuad) {
    return localQuad<change.layers.x ? TERRAIN_SOLID :
           localQuad<change.layers.x+change.layers.y ? TERRAIN_CUTOUT : TERRAIN_TRANSLUCENT;
}
TerrainVertex meshVertex(uint quad,uint vertex) {
    uint w=meshHeader.x*8u+quad*20u+vertex*5u;
    uint attr=meshWords[w+4u];
    return TerrainVertex(terrainPosition(uvec2(meshWords[w],meshWords[w+1u])),terrainUv(meshWords[w+3u]),
        unpackUnorm4x8(meshWords[w+2u]),terrainLight(attr),(attr>>19u)&31u,(attr>>16u)&7u);
}
#endif
#endif
