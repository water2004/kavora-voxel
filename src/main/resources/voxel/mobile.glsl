#ifndef VOXEL_MOVING_EMITTERS
#define VOXEL_MOVING_EMITTERS
// HeldLights packs a prefix table and unsized index lists. Addresses
// are word offsets, so the CPU can grow the light set without a shader cap.
layout(std430,binding=108) readonly buffer MovingEmitters { uint words[]; } movingData;

uvec2 movingRange(vec3 p) {
    ivec3 t=clamp(ivec3(floor(p)),ivec3(0),ivec3(127,63,127))>>3;
    int i=t.x+16*(t.z+16*t.y);
    return uvec2(movingData.words[i],movingData.words[i+1]);
}

vec4 movingRecord(uint i) {
    return uintBitsToFloat(uvec4(movingData.words[i],movingData.words[i+1],
            movingData.words[i+2],movingData.words[i+3]));
}

// Reject history when the source appears, vanishes or changes colour.
// Motion within a source radius can retain part of the previous coverage.
float movingChange(vec3 p) {
    if (!hasMovingLights) return 0.;
    uvec2 span=movingRange(p);
    float response=0.;
    for (uint i=span.x;i<span.y;i++) {
        uint at=movingData.words[i];
        vec4 old=movingRecord(at+8);
        if (old.w==0.) continue;
        vec3 a=movingRecord(at).xyz-p,b=old.xyz-p;
        float r2=min(dot(a,a),dot(b,b));
        float weight=1.-smoothstep(100.,196.,r2);
        float motion=old.w<0. ? 1. : old.w/(old.w+movingRecord(at+4).w);
        response=max(response,weight*motion);
    }
    return response;
}
#endif
