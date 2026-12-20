// The voxel palette provides a dominant face and its orientation. Recover
// the same tangent frame for off-screen hits and 1 m column fallback.
// An unresolved column without a material ID keeps its measured mean.
layout(binding=KV_BIND_LAB_INDEX) uniform usampler2D u_LabIndex;
layout(binding=KV_BIND_LAB_PLANES) uniform sampler2D u_LabPlanes;
#define LAB_ATLAS blockAtlas
#define LAB_RAY
#include "api/lab_sample.glsl"
#undef LAB_RAY
#undef LAB_ATLAS

vec4 sampleFace(uint id,vec3 local,vec3 n,vec3 ray,float span,vec3 tint,out Lab lab) {
    int face = faceIndex(n);
    FaceFrame f = faceFrame(id,face,local);
    vec2 margin = min((f.hi-f.lo)*.5,.5/textureSize(blockAtlas,0));
    vec2 uv = clamp(mix(f.lo,f.hi,f.st),f.lo+margin,f.hi-margin);
    vec2 slope = (f.hi-f.lo)*span;
    vec2 du = vec2(slope.x,0.), dv = vec2(0.,slope.y);
    lab = unpainted(n);
    if ((packFlags&16384)!=0 && id!=0u) {
        LabSample m = sampleLab(uv,du,dv,n,ray,f.t,f.b,vec4(0.,0.,0.,quality.normal_strength),-1);
        lab = Lab(m.normal,m.ao,uvec4(round(m.spec*255.)),m.flags);
    }
    if ((lab.maps&1u)==0u)
        addRelief(blockAtlas,lab.normal,modelSurfaceTag(id,face),du,dv,f.t,f.b,uv);
    return faceColor(id,face,f,uv,span,tint);
}
