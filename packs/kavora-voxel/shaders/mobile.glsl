#ifndef VOXEL_MOVING_EMITTERS
#define VOXEL_MOVING_EMITTERS
#include "api/lights.glsl"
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
