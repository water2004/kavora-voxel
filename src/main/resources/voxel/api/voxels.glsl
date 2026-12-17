// Pack-selected, read-only scene inputs. Unrequested streams are never bound.
#ifdef KV_INPUT_WORLD_CELLS
layout(std430,binding=KV_INPUT_WORLD_CELLS) readonly buffer World {
    uvec2 cells[KV_PAGE_COUNT*4096];
    uint sectionRevision[KV_PAGE_COUNT];
    uint changedSectionCount;
    uint changedSectionSlots[KV_PAGE_COUNT];
    uint editedPages[(KV_PAGE_COUNT+31)/32];
};
#endif
#ifdef KV_INPUT_WORLD_MODELS
struct Optical { uvec4 info; uvec4 uv[3]; uvec4 boxes[2]; uvec4 material; };
layout(std430,binding=KV_INPUT_WORLD_MODELS) readonly buffer BlockModels {
    Optical palette[32768];
#ifdef KV_ATTRIBUTE_COUNT
    float modelAttributes[];
#endif
};
#endif
#ifdef KV_INPUT_WORLD_BRICKS
layout(std430,binding=KV_INPUT_WORLD_BRICKS) readonly buffer VoxelIndex {
    int bricks[KV_PAGE_COUNT*64]; // flat water layers, bit 3 cutouts, -1 mixed
    uvec2 pointSources[KV_PAGE_COUNT*64]; // one bit per point emitter in XZY order
};
#endif
#ifdef KV_INPUT_WORLD_PRECIPITATION
layout(std430,binding=KV_INPUT_WORLD_PRECIPITATION) readonly buffer Precipitation {
    uint precipitation[KV_SECTIONS.x*KV_SECTIONS.z*128];
};
#endif
#ifdef KV_INPUT_WORLD_EMISSIVE_FACES
layout(std430,binding=KV_INPUT_WORLD_EMISSIVE_FACES) readonly buffer AreaSources {
    uint patches[KV_PAGE_COUNT*17]; // exposed emissive rectangles by receiving section
};
#endif
#ifdef KV_INPUT_WORLD_EMITTERS
struct EmitterSection { uint summary[64]; uvec2 points; uvec2 areas; };
layout(std430,binding=KV_INPUT_WORLD_EMITTERS) readonly buffer EmitterBricks {
    EmitterSection emitterSections[16384]; // 4 m summaries in a 32 x 16 x 32 section ring
};
#endif
