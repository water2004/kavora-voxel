#include "cloud_grid.glsl"
layout(binding=170) uniform sampler3D materialTex;
layout(binding=152) uniform sampler3D clearanceTex;

vec4 fetchMaterial(int level,vec2 p,float k) {
    return textureLod(materialTex,cloudUVW(level,cloudGridXZ(level,p),k),0.);
}

vec4 materialAt(int level,vec2 p,float k,float r) {
    vec4 v=fetchMaterial(level,p,k);
    float blend=smoothstep(CLOUD_JOIN[level],CLOUD_END[level],r);
    if (level<3 && blend>0.) v=mix(v,fetchMaterial(level+1,p,k),blend);
    if (level==3) v*=1.-blend;
    return v;
}

// The smooth density is the profile times the parcel's density
// multiplier. Erosion and its nonlinear transfer apply only to detailed
// samples (Schneider, Nubis Cubed, 2023, speaker notes pp. 90, 125).
float bulkWater(vec4 v) {
    return v.g;
}

float macroWater(vec3 p) {
    if (p.y<=CLOUD_BASE || p.y>=CLOUD_BASE+CLOUD_EXTENT) return 0.;
    float r=length(p.xz);
    if (r>CLOUD_RANGE) return 0.;
    return bulkWater(materialAt(cloudLevel(r),p.xz,heightCell(p.y),r));
}

// Empty distance is measured between 4 x 4 x 4 *bricks*. The distance
// transform gives a cube containing no occupied brick centres. Subtract
// half a brick and the trilinear footprint, then intersect this smaller
// box with the actual ray. Convert Y bounds through the inverse stretch.
float emptyStep(int level,vec2 p,float k,vec3 invD,vec3 direction) {
    vec3 g=vec3(cloudGridXZ(level,p),k)*.25;
    ivec3 brick=ivec3(floor(g));
    ivec3 id=ivec3(brick.xy&63,clamp(brick.z,0,31)+level*32);
    float distance=round(255.*texelFetch(clearanceTex,id,0).r);
    if (distance<1.) return 0.;
    // At distance one a point can already lie within a neighbour's
    // interpolation footprint, even if the ray is heading away from it.
    vec3 delta=fract(g)-.5;
    float halfSize=distance-.626;
    if (any(greaterThanEqual(abs(delta),vec3(halfSize)))) return 0.;
    vec3 face=4.*(halfSize-delta*direction.xzy);
    vec2 d=face.xy*cloudResidual[level].z*invD.xz;
    float bound=clamp(k+direction.y*face.z,0.,128.);
    float y=abs(cloudHeight(bound)-cloudHeight(k))*invD.y;
    if (bound<=0. || bound>=128.) y=1e8;
    return max(0.,min(min(d.x,d.y),y));
}
