layout(binding=KV_INPUT_RAY_SCENE) uniform accelerationStructureEXT rayScene;
#ifdef KV_INPUT_RAY_SECTIONS
#include "api/terrain.glsl"
// Ray queries use the terrain instances supplied by the acceleration pass.
// Instance custom indices address the same section table used for coverage.
layout(buffer_reference, std430, buffer_reference_align=4) readonly buffer RayFaces { uint words[]; };
struct RaySlot {
    ivec4 section;
    RayFaces faces;
    uvec2 counts; // opaque, candidate quads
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

#ifdef KV_RAY_STRIDE
// Payload order matches the primitive indices of the selected partitions.
// For candidate-only payloads call this only for candidate intersections.
struct RayFace { RayFaces data; uint offset; uint first; };
RayFace rayFace(uint instance,uint geometry,uint primitive) {
    RaySlot slot=rays.slots[instance];
    uint quad=primitive>>1u;
#if KV_RAY_ALL
    if (geometry!=0u) quad+=slot.counts.x;
#endif
    return RayFace(slot.faces,quad*KV_RAY_STRIDE,2u*(primitive&1u));
}
uint rayTag(RayFace face) { return face.data.words[face.offset]&31u; }
uint rayLayer(RayFace face) { return face.data.words[face.offset]>>8u; }
uint rayCorner(RayFace face,uint i) { return (face.first+i)&3u; }
#ifdef KV_RAY_UV
vec2 rayUv(RayFace face,uint i) {
    return terrainUv(face.data.words[face.offset+KV_RAY_UV+rayCorner(face,i)]);
}
vec2 rayUv(RayFace face,vec2 b) {
    return rayUv(face,0u)*(1.-b.x-b.y)+rayUv(face,1u)*b.x+rayUv(face,2u)*b.y;
}
#endif
#ifdef KV_RAY_COLOR
vec4 rayColor(RayFace face,uint i) {
    return unpackUnorm4x8(face.data.words[face.offset+KV_RAY_COLOR+rayCorner(face,i)]);
}
#endif
#ifdef KV_RAY_LIGHT
uvec2 rayLight(RayFace face,uint i) {
    return terrainLight(face.data.words[face.offset+KV_RAY_LIGHT+rayCorner(face,i)]);
}
#endif
#ifdef KV_RAY_POSITION
vec3 rayPosition(RayFace face,uint i) {
    uint at=face.offset+KV_RAY_POSITION+2u*rayCorner(face,i);
    return terrainPosition(uvec2(face.data.words[at],face.data.words[at+1u]));
}
#endif
#endif
#endif
