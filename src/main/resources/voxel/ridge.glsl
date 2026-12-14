#ifndef VOXEL_RIDGE
#define VOXEL_RIDGE
#include "columns.glsl"

// The 26.3 directional light moves in XY. The cache stores the upper
// blocker defining the shadow at the lit X edge of each 1, 2 or 4 m cell.
layout(binding=47,r32f) uniform image2D ridgeImage;

ivec2 marginAt(ivec2 c) {
    return ivec2(c.x+256*(c.y&3),3072+(c.y>>2));
}

float blockerTop(uvec3 data) {
    int material = columnKind(data);
    if (material<=1) return -32768.;
    if (material==3 || material==5) {
        float drop = columnDrop(data);
        return drop>=NO_FLOOR ? -32768. : columnGround(data);
    }
    return columnTop(data);
}

float ridgeSlope(vec3 L) { return min(512.,L.y/max(.001,abs(L.x))); }

// Store height in ninths (signed 16 bit) and the blocker's X coordinate
// (10 bit) in a normal, finite R32F value. Reproject that edge every frame
// even when the parallel scan is reused for a small change in elevation.
const uint NO_RIDGE = 0x38000000u;
// The scan already stores the winning caster. Project its separation
// onto the finite sun disk. Integrate the two neighbouring Z intervals
// separately so one row's blocker cannot widen the other row's shadow.
float ridgeOcclusion(ivec2 cell,float dx,float rowEdge,float side,float h,vec3 L) {
    uint ref = floatBitsToUint(imageLoad(ridgeImage,cell).r);
    if (ref==NO_RIDGE) return 0.;
    float blocks = float(abs(int((ref>>16)&1023u)-cell.x)-1);
    float travelX = max(0.,dx+blocks*side);
    float height = float(bitfieldExtract(int(ref),0,16))*(1./9.);
    // Signed distance measured perpendicular to the beam, in metres.
    float c = max(.001,abs(L.x));
    float depth = (height-h-.04)*c-travelX*L.y;
    float projected = travelX*c+max(0.,height-h)*L.y;
    float width = clamp(projected*SUN_RADIUS,.075,.5*side);
    return smoothstep(-width,width,depth)*smoothstep(-width,width,rowEdge);
}

#ifndef SKY_BACKGROUND
// The End's beam always travels from +X. Its Y intercept is invariant
// along the ray. Map the possible range [-168,424] into the same 1024
// samples per row used for the Overworld silhouette.
float islandBin(float intercept) { return 288.+1.625*intercept; }

// Reproject the nearest caster to the receiver's exact intercept.
// Depth bins alone would darken a level plateau at each block edge.
float spanShadow(ivec2 q,float receiver,float side,float intercept,float slope) {
    uint bits = floatBitsToUint(imageLoad(ridgeImage,q).r)&0x0fffffffu;
    float depth = float(bits>>17);
    if (depth<=max(0.,receiver)) return 0.;
    float top = float((bits>>8)&511u);
    float base = float(bits&255u);
    float y = intercept+side*(depth-513.)*slope;
    float dist = min(top-y,y+side*slope-base);
    return smoothstep(-.035*side,.065*side,dist);
}

float islandLight(vec2 xz,float h,float slope,float skipX,float highest) {
    float visibility = 1.;
    for (int i=0;i<3;i++) {
        if (h+skipX*slope>=highest) break;
        float side = float(1<<i);
        int row = int(floor(xz.y/side))+512;
        float x = (xz.x+skipX)/side;
        if (uint(row)>=1024u || x>=512.) continue;
        float bin = islandBin((h-xz.x*slope)/side)-.5;
        if (!(bin>=0. && bin<1023.)) continue;
        ivec2 q = ivec2(int(bin),row+1024*i);
        float receiver = floor(x)+513.;
        float at = h-xz.x*slope;
        float a = spanShadow(q,receiver,side,at,slope);
        float b = spanShadow(q+ivec2(1,0),receiver,side,at,slope);
        visibility *= 1.-max(a,b);
        if (visibility<=0.) break;
        skipX = 512.*side-xz.x-.001;
    }
    return visibility;
}
#endif

float ridgeLight(vec3 p, vec3 L, float skipX) {
    float h = p.y+float(originFrame.y);
    float highest = float(terrain.ring.w);
    if (terrain.ring.z==0 || h>=highest) return 1.;
    float signX = L.x<0. ? -1. : 1.;
    float k = ridgeSlope(L);
    vec2 xz = p.xz-vec2(terrain.ring.xy*16-originFrame.xz);
#ifndef SKY_BACKGROUND
    if (inEnd) return islandLight(xz,h,k,skipX,highest);
#endif
    float visibility = 1.;
    // Query finer pages first. The last internal cell of a coarser
    // ring carries only the shadow reaching us from beyond that edge.
    for (int i=0;i<3;i++) {
        if (h+skipX*k>=highest) break;
        float side = float(1<<i);
        vec2 q = (xz+vec2(skipX*signX,0.))/side;
        ivec2 cell = ivec2(floor(q))+512;
        if (any(greaterThanEqual(uvec2(cell),uvec2(1024)))) continue;
        float gap = signX<0. ? fract(q.x) : 1.-fract(q.x);
        float dx = skipX+gap*side;
        float off = fract(q.y)-.5;
        float edge = (.5-abs(off))*side;
        int row = cell.y+(off<0. ? -1 : 1);
        cell.y += 1024*i;
        float blocked = ridgeOcclusion(cell,dx,edge,side,h,L);
        if (uint(row)<1024u && edge<.5*side)
            blocked += ridgeOcclusion(ivec2(cell.x,row+1024*i),dx,-edge,side,h,L);
        visibility = min(visibility,max(0.,1.-blocked));
        if (visibility==0.) return 0.;
        skipX = 512.*side-signX*xz.x-.001;
    }
    return visibility;
}

// Follow the light to the last local column before querying the height
// envelope. This keeps partial blocks and caves inside the exact sweep.
float ridgeBeyondLocal(vec3 p, vec3 L) {
    float dx = L.x<0. ? p.x : 128.-p.x;
    float top = (64.-p.y)*abs(L.x)/max(.0001,L.y);
    return ridgeLight(p,L,max(0.,min(dx,top)-.001));
}
#endif
