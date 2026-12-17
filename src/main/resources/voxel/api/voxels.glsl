// OpticalPalette, one 96-byte record per baked block state.
struct Optical { uvec4 info; uvec4 uv[3]; uvec4 boxes[2]; };
layout(std430,binding=KV_BIND_VOXELS) readonly buffer World {
    uvec2 cells[1048576];
    Optical palette[32768];
    int bricks[16384]; // flat water layers (0 = air), bit 3 = cutouts, -1 = mixed
    uint lights[2048*26]; // 8³ tiles, two header words and 24 emitter positions
    uint precipitation[8192];
    uint patches[256*17]; // exposed lava faces per receiving section
    uint quarters[1048576]; // 4 m emitter and medium summaries in a 32 x 16 x 32 section ring
};
