// Ray queries use the terrain instances supplied by the acceleration pass.
// Instance custom indices address the same section table used for coverage.
layout(buffer_reference, std430, buffer_reference_align=4) readonly buffer ShadowFaces { uint words[]; };
struct RaySlot {
    ivec4 section;
    ShadowFaces faces;
};
layout(binding=KV_INPUT_RAY_SCENE) uniform accelerationStructureEXT casters;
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
