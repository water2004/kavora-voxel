#ifndef VOXEL_RIDGE
#define VOXEL_RIDGE
#include "columns.glsl"

// The 26.3 directional light moves in XY. The cache stores the upper
// blocker defining the shadow at the lit X edge of each 1, 2 or 4 m cell.
layout(binding=47,r32f) uniform image2D ridgeImage;

ivec2 marginAt(ivec2 c) {
    return ivec2(c.x+256*(c.y&3),3072+(c.y>>2));
}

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

// Store height in ninths (signed 16 bit) and the blocker's X coordinate
// (10 bit) in a normal, finite R32F value. Reproject that edge every frame
// even when the parallel scan is reused for a small change in elevation.
const uint NO_RIDGE = 0x38000000u;
float ridgeHeight(ivec2 cell,float slope) {
    uint ref = floatBitsToUint(imageLoad(ridgeImage,cell).r);
    if (ref==NO_RIDGE) return -32768.;
    int delta = abs(int((ref>>16)&1023u)-cell.x)-1;
    return float(bitfieldExtract(int(ref),0,16))*(1./9.)-float(delta)*slope;
}

float ridgeLight(vec3 p, vec3 L, float skipX) {
    float h = p.y+float(originFrame.y);
    float highest = float(terrain.ring.w);
    if (terrain.ring.z==0 || h>=highest) return 1.;
    float signX = L.x<0. ? -1. : 1.;
    float k = ridgeSlope(L);
    vec2 xz = p.xz-vec2(terrain.ring.xy*16-originFrame.xz);
    float edge = -32768.;
    // Query finer pages first. The last internal cell of a coarser
    // ring carries only the shadow reaching us from beyond that edge.
    for (int i=0;i<3;i++) {
        if (h+skipX*k>=highest) break;
        float side = float(1<<i);
        vec2 q = (xz+vec2(skipX*signX,0.))/side;
        ivec2 cell = ivec2(floor(q))+512;
        if (any(greaterThanEqual(uvec2(cell),uvec2(1024)))) continue;
        float gap = signX<0. ? fract(q.x) : 1.-fract(q.x);
        float boundary = ridgeHeight(cell+ivec2(0,1024*i),k*side);
        edge = max(edge,boundary-(skipX+gap*side)*k);
        if (edge>h+.11+.11*k) return 0.;
        skipX = 512.*side-signX*xz.x-.001;
    }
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
