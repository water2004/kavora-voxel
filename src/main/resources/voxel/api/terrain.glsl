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
TerrainVertex decodeTerrainVertex(uvec2 position, uint color, uint uv, uint attr) {
    return TerrainVertex(terrainPosition(position),terrainUv(uv),unpackUnorm4x8(color),
        terrainLight(attr),(attr>>19u)&31u,(attr>>16u)&7u);
}
#ifdef KV_INPUT_TERRAIN_MESH
// Draw terrainSlots instances. Slots are frame-local, including padding at page ends.
layout(std430,binding=KV_INPUT_TERRAIN_MESH) readonly buffer ResidentTerrain {
    uint terrainWords[];
};
uint terrainPageOffset(uint slot) {
    return (slot/uint(KV_TERRAIN_PAGE_QUADS))*uint(KV_TERRAIN_PAGE_WORDS);
}
bool terrainQuad(uint slot,out ivec3 section,out uint layer) {
    uint page=terrainPageOffset(slot);
    section=ivec3(terrainWords[page],terrainWords[page+1u],terrainWords[page+2u]);
    uint meta=terrainWords[page+3u];
    layer=meta>>16u;
    return (slot%uint(KV_TERRAIN_PAGE_QUADS))<(meta&65535u);
}
TerrainVertex terrainVertex(uint slot,uint vertex) {
    uint w=terrainPageOffset(slot)+uint(KV_TERRAIN_PAGE_HEADER_WORDS)
          +(slot%uint(KV_TERRAIN_PAGE_QUADS))*uint(KV_TERRAIN_QUAD_WORDS)+vertex*uint(KV_TERRAIN_VERTEX_WORDS);
    return decodeTerrainVertex(uvec2(terrainWords[w],terrainWords[w+1u]),
        terrainWords[w+2u],terrainWords[w+3u],terrainWords[w+4u]);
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
    uint w=uint(KV_TERRAIN_CHANGE_WORDS)*i;
    return MeshChange(ivec3(meshWords[w],meshWords[w+1u],meshWords[w+2u]),meshWords[w+3u],
        uvec3(meshWords[w+4u],meshWords[w+5u],meshWords[w+6u]),meshWords[w+7u]!=0u);
}
uint meshLayer(MeshChange change,uint localQuad) {
    return localQuad<change.layers.x ? TERRAIN_SOLID :
           localQuad<change.layers.x+change.layers.y ? TERRAIN_CUTOUT : TERRAIN_TRANSLUCENT;
}
TerrainVertex meshVertex(uint quad,uint vertex) {
    uint w=meshHeader.x*uint(KV_TERRAIN_CHANGE_WORDS)+quad*uint(KV_TERRAIN_QUAD_WORDS)+vertex*uint(KV_TERRAIN_VERTEX_WORDS);
    return decodeTerrainVertex(uvec2(meshWords[w],meshWords[w+1u]),
        meshWords[w+2u],meshWords[w+3u],meshWords[w+4u]);
}
#endif
#endif
