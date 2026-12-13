#ifndef VOXEL_RIDGE
#define VOXEL_RIDGE
#include "columns.glsl"

// The 26.3 directional light moves in XY. The cache stores the upper
// shadow boundary at the light-facing X edge of every one-metre column.
layout(binding=47,r32f) uniform image2D ridgeImage;

float blockerTop(uvec2 data) {
    int material = columnKind(data);
    if (material<=1) return -32768.;
    if (material==3 || material==5) {
        float drop = columnDrop(data);
        return drop>=255. ? -32768. : columnGround(data);
    }
    return columnTop(data);
}

float ridgeSlope(vec3 L) { return min(512.,L.y/max(.001,abs(L.x))); }

ivec2 ridgeOrigin() { return (terrain.ring.xy-32)*16-originFrame.xz; }

float ridgeLight(vec3 p, vec3 L, float skipX) {
    if (terrain.ring.z==0 || p.y+float(originFrame.y)>=float(terrain.ring.w)) return 1.;
    float signX = L.x<0. ? -1. : 1.;
    float k = ridgeSlope(L);
    vec2 xz = p.xz+vec2(skipX*signX,0.);
    ivec2 cell = ivec2(floor(xz))-ridgeOrigin();
    float h = p.y+float(originFrame.y)+skipX*k;
    if (any(greaterThanEqual(uvec2(cell),uvec2(1024)))) return 1.;
    float gap = signX<0. ? fract(xz.x) : 1.-fract(xz.x);
    float edge = imageLoad(ridgeImage,cell).r - gap*k;
    float width = .06+.11*k;
    return smoothstep(-width,width,h+.04-edge);
}

// Follow the light to the last local column before querying the height
// envelope. This keeps partial blocks and caves inside the exact sweep.
float ridgeBeyondLocal(vec3 p, vec3 L) {
    float dx = L.x<0. ? p.x : 128.-p.x;
    float top = (64.-p.y)*abs(L.x)/max(.0001,L.y);
    return ridgeLight(p,L,max(0.,min(dx,top)-.001));
}
#endif
