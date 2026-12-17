// Pack-selected, read-only scene inputs. Unrequested streams are never bound.
#ifdef KV_BIND_VOXELS
layout(std430,binding=KV_BIND_VOXELS) readonly buffer World {
    uvec2 cells[1048576];
    uint sectionRevision[256];
    uint changedSectionCount;
    uint changedSectionSlots[256];
    uint editedPages[8];
};
#endif
#ifdef KV_BIND_BLOCK_MODELS
struct Optical { uvec4 info; uvec4 uv[3]; uvec4 boxes[2]; uvec4 material; };
layout(std430,binding=KV_BIND_BLOCK_MODELS) readonly buffer BlockModels {
    Optical palette[32768];
};
#endif
#ifdef KV_BIND_VOXEL_INDEX
layout(std430,binding=KV_BIND_VOXEL_INDEX) readonly buffer VoxelIndex {
    int bricks[16384]; // flat water layers, bit 3 cutouts, -1 mixed
    uvec2 pointSources[16384]; // one bit per point emitter in XZY order
};
#endif
#ifdef KV_BIND_PRECIPITATION
layout(std430,binding=KV_BIND_PRECIPITATION) readonly buffer Precipitation {
    uint precipitation[8192];
};
#endif
#ifdef KV_BIND_AREA_SOURCES
layout(std430,binding=KV_BIND_AREA_SOURCES) readonly buffer AreaSources {
    uint patches[256*17]; // exposed emissive rectangles by receiving section
};
#endif
#ifdef KV_BIND_EMITTER_BRICKS
struct EmitterSection { uint summary[64]; uvec2 points; uvec2 areas; };
layout(std430,binding=KV_BIND_EMITTER_BRICKS) readonly buffer EmitterBricks {
    EmitterSection emitterSections[16384]; // 4 m summaries in a 32 x 16 x 32 section ring
};
#endif
