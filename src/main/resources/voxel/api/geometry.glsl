layout(binding=KV_INPUT_RAY_SCENE) uniform accelerationStructureEXT rayScene;
#ifdef KV_INPUT_RAY_SECTIONS
#include "api/terrain.glsl"
// Ray queries use the terrain instances supplied by the acceleration pass.
// Instance custom indices address the same section table used for coverage.
layout(buffer_reference, std430, buffer_reference_align=4) readonly buffer RayFaces { uint words[]; };
struct RaySlot {
    ivec4 section; // w: 0 empty, -1 double-sided, otherwise 1 + foliage quad count
    RayFaces faces;
};
layout(std430,binding=KV_INPUT_RAY_SECTIONS) readonly buffer RayInstances {
    ivec4 anchor;
    vec4 extent;
    RaySlot slots[];
} rays;

bool meshPresent(ivec3 section) {
    uint h=uint(section.x)*0x8da6b343u ^ uint(section.y)*0xd8163841u ^ uint(section.z)*0xcb1ab31fu;
    uint mask=uint(rays.anchor.w);
    for (;;) {
        ivec4 tag=rays.slots[h&mask].section;
        if (tag.w==0) return false;
        if (all(equal(section,tag.xyz))) return true;
        h++;
    }
}

// Each tree has at most one candidate geometry. Its primitive indices
// start at zero even when the same tree also contains opaque geometry.
vec2 rayUv(RayFaces faces,uint triangle,vec2 b) {
    uint base=(triangle>>1u)*4u;
    uint first=(triangle&1u)*2u;
    vec2 a=terrainUv(faces.words[base+first]);
    vec2 c=terrainUv(faces.words[base+first+1u]);
    vec2 d=terrainUv(faces.words[base+((first+2u)&3u)]);
    return a*(1.-b.x-b.y)+c*b.x+d*b.y;
}
#endif
