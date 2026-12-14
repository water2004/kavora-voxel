#ifndef VOXEL_OUTLINE
#define VOXEL_OUTLINE
// Intersect the cached outline inside the DDA interval, including internal
// stair risers. A bounding box never blocks the whole cell by construction.
bool outlineHit(uint id,vec3 o,vec3 inv,float end,inout float t,inout vec3 normal) {
    uint count = palette[id].info.z & 15u;
    float nearest = 1e30;
    for (uint i=0u; i<count; ++i) {
        uint box = palette[id].boxes[i>>2u][i&3u];
        vec3 lo = vec3((uvec3(box)>>uvec3(0,5,10))&31u)/16.;
        vec3 hi = vec3((uvec3(box)>>uvec3(15,20,25))&31u)/16.;
        vec3 a = (lo-o)*inv, b = (hi-o)*inv;
        vec3 entry = min(a,b), exitT = max(a,b);
        float near = max(entry.x,max(entry.y,entry.z));
        float far = min(exitT.x,min(exitT.y,exitT.z));
        if (near>=nearest || far<=max(t,near)+.00001) continue;
        nearest = max(t,near);
        vec3 axis = near==entry.x ? vec3(1.,0.,0.) : near==entry.y ? vec3(0.,1.,0.) : vec3(0.,0.,1.);
        normal = -sign(inv)*axis;
    }
    if (nearest>end) return false;
    t = nearest;
    return true;
}
#endif
