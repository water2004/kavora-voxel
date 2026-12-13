#include "water_medium.glsl"

// Trace toward the bent solar beam until it reaches an exit face.
// In this dimension the sun lies in XY. A horizontal entry approximation
// keeps the refracted direction in this plane even at cell crossings.
float beamLength(vec3 p,vec3 d) {
    ivec3 cell = ivec3(floor(p));
    ivec2 stepDir = ivec2(d.x<0. ? -1 : 1,1);
    vec2 inv = 1./max(abs(d.xy),vec2(1e-6));
    vec2 t = abs(vec2(cell.xy+max(ivec2(0),stepDir))-p.xy)*inv;
    for (int i=0;i<56;i++) {
        float next = min(t.x,t.y);
        ivec2 crossAxis = ivec2(lessThanEqual(t,vec2(next)));
        t += vec2(crossAxis)*inv;
        cell.xy += stepDir*crossAxis;
        uint type = kind(voxel(cell));
        if (type==2u || type==0u) return -1.;
        if (type!=3u) return next;
    }
    return -1.;
}

// The shadow atlas accumulates extinction along the straight air beam.
// Query it at the interface. Only the bent segment below it absorbs water.
vec3 waterSunlight(vec3 p,vec3 air,vec3 bent,out float path) {
    path = beamLength(p,bent);
    if (path<0.) return vec3(0.);
    vec3 q = p+bent*(path+.012);
    vec3 trans = columnVisibility(q,air);
    if (air.y>.04) trans *= cloudLight(positionTime.xyz+(q-eye),air,secondsNow,weather);
    return trans*exp(-WATER_EXTINCTION*path)*waterBeam(air,bent);
}
