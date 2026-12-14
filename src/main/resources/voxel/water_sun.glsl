#include "water_medium.glsl"

// Trace toward the bent solar beam until it reaches an exit face.
// In this dimension the sun lies in XY. A horizontal entry approximation
// keeps the refracted direction in this plane even at cell crossings.
float beamLength(vec3 p,vec3 d,bool detailed,out vec3 tint) {
    tint = vec3(1.);
    ivec3 cell = ivec3(floor(p));
    ivec2 stepDir = ivec2(d.x<0. ? -1 : 1,1);
    ivec2 edge = max(ivec2(0),stepDir);
    vec2 inv = vec2(stepDir)/max(abs(d.xy),vec2(1e-9));
    // Bound the traversal by extent and slope (|dx/dy| <= 1.135).
    float entered = 0.;
    for (int i=0;i<140;i++) {
        if (any(greaterThanEqual(uvec3(cell),uvec3(extent)))) break;
        int layers = detailed ? brickInfo(cell) : flatLayers(cell);
        ivec2 brick = cell.xy & ~3;
        if (layers>=0 && layers<=4) {
            if (cell.y>=brick.y+layers) return entered;
            // A flat 4-cube has one interface. Cross only its liquid
            // interval and resolve a possible tie on the next face.
            precise vec2 t = (vec2(brick+4*edge)-p.xy)*inv;
            float surface = (float(brick.y+layers)-p.y)*inv.y;
            if (surface<t.x && layers<4) return surface;
            entered = min(t.x,t.y);
            ivec2 at = clamp(ivec2(floor(p.xy+d.xy*entered)),brick,brick+3);
            precise vec2 lo = (vec2(at+1-edge)-p.xy)*inv;
            precise vec2 hi = (vec2(at+edge)-p.xy)*inv;
            ivec2 back = ivec2(greaterThan(lo,vec2(entered)));
            ivec2 forward = ivec2(lessThanEqual(hi,vec2(entered)));
            cell.xy = at + (forward-back)*stepDir;
            continue;
        }
        uvec2 data = voxel(cell);
        uint type = kind(data);
        if (type==2u || type==0u) return -1.;
        if (type!=3u) return entered;
        precise vec2 t = (vec2(cell.xy+edge)-p.xy)*inv;
        if (detailed && isSheet(data)) {
            // Thin kelp can cut a beam without sealing a whole cubic metre.
            // Skip the first few cm to avoid intersecting the receiver.
            Hit leaf;
            leaf.t = max(.048,entered);
            leaf.wet = 0.;
            if (sheetHit(data,cell,p,d,min(t.x,t.y),leaf))
                tint *= vec3(.25,.49,.34)+.28*leaf.sheet;
        }
        entered = min(t.x,t.y);
        cell.xy += stepDir*ivec2(lessThanEqual(t,t.yx));
    }
    return -1.;
}

// The shadow atlas accumulates extinction along the straight air beam.
// Query it at the interface. Only the bent segment below it absorbs water.
vec3 waterSunlight(vec3 p,vec3 air,vec3 bent,bool detailed,out float path) {
    vec3 tint;
    path = beamLength(p,bent,detailed,tint);
    if (path<0.) return vec3(0.);
    vec3 q = p+bent*(path+.012);
    vec3 trans = columnVisibility(q,air);
    if (air.y>.04) trans *= cloudLight(positionTime.xyz+(q-eye),air,secondsNow,weather);
    return tint*trans*exp(-WATER_EXTINCTION*path)*waterBeam(air,bent);
}
