// DistantWindow + TerrainPage. All addresses within a page are relative
// uint indices. Never follow a directory entry without checking its tag.
layout(std430,binding=KV_INPUT_TERRAIN_OCTREE) readonly buffer Distant {
    ivec4 ring;
    ivec4 known;
    ivec4 sectors[256];
    ivec4 directory[65536];
    uint words[];
} terrain;
