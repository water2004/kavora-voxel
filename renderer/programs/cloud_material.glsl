#include "cloud_grid.glsl"
layout(binding=146) uniform sampler3D structureTex;
layout(binding=148) uniform sampler3D climateTex;
layout(binding=152) uniform sampler3D clearanceTex;

vec4 fetchMaterial(int level,vec2 p,float k) {
    vec2 grid=cloudGridXZ(level,p);
    vec4 mass=textureLod(structureTex,cloudUVW(level,grid,k),0.);
    if (mass.r<.015) return vec4(0.);
    vec2 climate=textureLod(climateTex,vec3(grid/256.,(float(level)+.5)/4.),0.).rg;
    vec3 parcel=mass.gba/mass.r;
    // Saturated parcels form first at the base of the updraft. As a
    // frontal band moves by, higher thresholds let the crown grow or decay.
    float vertical=smoothstep(12.,37.,k);
    float humidity=mix(climate.r,climate.g,.19+.54*vertical);
    float maturity=smoothstep(-.17,.075,humidity-parcel.z);
    float profile=mass.r*maturity;
    return vec4(profile,parcel.x*profile,parcel.y*profile,humidity*profile);
}

vec4 materialAt(int level,vec2 p,float k,float r) {
    vec4 v=fetchMaterial(level,p,k);
    float blend=smoothstep(CLOUD_JOIN[level],CLOUD_END[level],r);
    if (level<3 && blend>0.) v=mix(v,fetchMaterial(level+1,p,k),blend);
    if (level==3) v*=1.-blend;
    return v;
}

// Low frequency extinction for optical depth and projected shadows.
// Includes an estimate of material lost to sub-voxel erosion.
float bulkWater(vec4 v) {
    float p=v.r;
    return smoothstep(.214,1.035,p)*mix(.42,1.,sqrt(saturate(v.g/max(p,.01))));
}

float macroWater(vec3 p) {
    if (p.y<=CLOUD_BASE || p.y>=CLOUD_BASE+CLOUD_EXTENT) return 0.;
    float r=length(p.xz);
    if (r>CLOUD_RANGE) return 0.;
    return bulkWater(materialAt(cloudLevel(r),p.xz,heightCell(p.y),r));
}

// Empty distance is measured between 4 x 4 x 2 *bricks*. The distance
// transform gives a cube containing no occupied brick centres. Subtract
// half a brick and the trilinear footprint, then intersect this smaller
// box with the actual ray. Convert Y bounds through the inverse stretch.
float emptyStep(int level,vec2 p,float k,vec3 invD,float dy) {
    vec3 g=vec3(.25*cloudGridXZ(level,p),.5*k);
    ivec3 brick=ivec3(floor(g));
    ivec3 id=ivec3(brick.xy&63,clamp(brick.z,0,31)+level*32);
    float distance=round(255.*texelFetch(clearanceTex,id,0).r);
    if (distance<1.) return 0.;
    vec3 delta=abs(fract(g)-.5);
    vec2 d=(distance-.626-delta.xy)*(4.*cloudResidual[level].z)*invD.xz;
    float cells=max(0.,2.*(distance-.751-delta.z));
    float bound=clamp(k+dy*cells,0.,64.);
    float y=abs(cloudHeight(bound)-cloudHeight(k))*invD.y;
    if (bound<=0. || bound>=64.) y=1e8;
    return max(0.,min(min(d.x,d.y),y));
}
