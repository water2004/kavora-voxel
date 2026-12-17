// The voxel palette provides a dominant face and its orientation. Recover
// the same tangent frame for off-screen hits and 1 m column fallback.
// An unresolved column without a material ID keeps its measured mean.
layout(binding=KV_BIND_LAB_INDEX) uniform sampler2D u_LabIndex;
#define LAB_ATLAS blockAtlas
#define LAB_RAY
#include "api/lab_sample.glsl"
#undef LAB_RAY
#undef LAB_ATLAS

Lab faceLab(uint id, int face, vec3 local, vec3 n, vec3 ray, float span) {
    if ((sizeFlags.z&16384)==0 || id==0u) return unpainted(n);
    uvec4 pair=palette[id].uv[face>>1];
    uvec2 region=(face&1)==0 ? pair.xy : pair.zw;
    vec2 lo=unpackUnorm2x16(region.x), hi=unpackUnorm2x16(region.y);
    vec2 f=face<2 ? local.xz : face<4 ? local.xy : local.zy;
    vec3 t=face<4 ? vec3(1.,0.,0.) : vec3(0.,0.,1.);
    vec3 b=face<2 ? vec3(0.,0.,1.) : vec3(0.,1.,0.);
    uint flags=palette[id].info.z>>(4+face*3);
    if ((flags&1u)!=0u) { f=f.yx; vec3 tmp=t; t=b; b=tmp; }
    if ((flags&2u)!=0u) { f.x=1.-f.x; t=-t; }
    if ((flags&4u)!=0u) { f.y=1.-f.y; b=-b; }
    vec2 margin=.5/textureSize(blockAtlas,0);
    vec2 uv=clamp(mix(lo,hi,f),lo+margin,hi-margin);
    vec2 slope=(hi-lo)*span;
    LabSample m=sampleLab(uv,vec2(slope.x,0.),vec2(0.,slope.y),n,ray,t,b);
    return Lab(m.normal,m.ao,uvec4(round(m.spec*255.)),m.flags);
}
