// Pack-selected, read-only scene inputs. Unrequested streams are never bound.
#ifdef KV_INPUT_WORLD_CELLS
layout(std430,binding=KV_INPUT_WORLD_CELLS) readonly buffer World {
    uvec2 worldCells[KV_PAGE_COUNT*4096];
    uint sectionRevision[KV_PAGE_COUNT];
    uint changedSectionCount;
    uint changedSectionSlots[KV_PAGE_COUNT];
    uint editedPages[(KV_PAGE_COUNT+31)/32];
    uint noiseBiomes[KV_PAGE_COUNT*128];
};
#endif
#ifdef KV_INPUT_WORLD_STATES
// Stable handles within worldGeneration. Shape ranges are (word offset,
// element count). State identity and block identity are registry indices.
struct BlockStateData {
    uvec4 identity; // state, block, flags, emitted light level
    uvec4 color;    // map, dye (0xffffffff if absent), particle mean, surface tag (5 bits) and sprite group
    uvec4 rule;     // material id, emission RGB override or -1, power bits, attribute row
    uvec4 shapes;   // outline, collision
    uvec4 mesh;     // quad range, fluid registry index, fluid amount
    vec4 offset;    // state.getOffset at the world origin
    vec4 sprite;    // particle / still-fluid UV rectangle
    vec4 lab;       // mean masked RGB in linear space
};
layout(std430,binding=KV_INPUT_WORLD_STATES) readonly buffer BlockStates {
#ifdef KV_ATTRIBUTE_WORDS
    float modelAttributes[KV_ATTRIBUTE_WORDS];
#endif
    BlockStateData worldStates[];
};
#endif
#ifdef KV_INPUT_WORLD_GEOMETRY
layout(std430,binding=KV_INPUT_WORLD_GEOMETRY) readonly buffer BlockGeometry {
    uint geometryWords[];
};
#endif
#ifdef KV_INPUT_WORLD_PRECIPITATION
layout(std430,binding=KV_INPUT_WORLD_PRECIPITATION) readonly buffer Precipitation {
    uint precipitation[KV_SECTIONS.x*KV_SECTIONS.z*128];
};
#endif
#ifdef KV_INPUT_WORLD_REGION
layout(std430,binding=KV_INPUT_WORLD_REGION) readonly buffer Region {
    uint regionWords[];
};
#endif
