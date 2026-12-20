#version 460 core
uniform sampler2D Sampler0;
#ifdef LAB_TARGET
layout(location=3) out vec4 details;
#endif
#ifdef LAB_PBR
#define LAB_ATLAS Sampler0
#ifndef LAB_SINGLE
uniform usampler2D u_LabIndex;
uniform sampler2D u_LabPlanes;
#endif
#ifdef LAB_HAS_N
uniform sampler2D u_LabNormal;
#define LAB_NORMAL u_LabNormal
#endif
#ifdef LAB_HAS_S
uniform sampler2D u_LabSpecular;
#define LAB_SPECULAR u_LabSpecular
#endif
#include "api/lab_sample.glsl"
#endif
layout(location=0) in vec3 cameraRelative;
layout(location=1) in vec4 tint;
layout(location=2) in vec2 uv;
layout(location=3) in vec2 level;
layout(location=4) in vec3 normal;
layout(location=5) in vec4 overlay;
layout(location=0) out vec4 result;
#ifdef ACTOR_DATA
layout(location=1) out vec4 motion;
layout(location=7) flat in uint drawRef;
layout(location=2) out uint reference;
#endif
#ifdef MOTION_READ
layout(location=6) in vec4 displacement;
vec4 packMotion(vec3 v) {
    vec3 s = sign(v)*clamp(log2(1.+abs(v)*16384.)/16.,0.,1.);
    uvec3 q = uvec3(ivec3(round(s*vec3(511.,127.,511.))) + ivec3(512,128,512));
    uint extra = ((q.x>>8u) | ((q.z>>8u)<<2u))<<4u;
    return vec4(q.x&255u,q.y,extra,q.z&255u)/255.;
}
#endif

vec2 encodeOct(vec3 n) {
    vec2 e = n.xy / max(1e-10, dot(abs(n), vec3(1.)));
    if (n.z < 0.) e = (1. - abs(e.yx)) * mix(vec2(-1.), vec2(1.), greaterThanEqual(e, vec2(0.)));
    return e * .5 + .5;
}

void main() {
#if defined(ACTOR_DATA) || defined(LAB_PBR)
    vec3 n = normal;
    vec3 face = cross(dFdx(cameraRelative), dFdy(cameraRelative));
    if (dot(n,n) < .0001) n = face;
    if (dot(n,cameraRelative) > 0.) n = -n;
#endif
#ifdef LAB_PBR
    vec2 coord=uv, du=dFdx(uv), dv=dFdy(uv);
    LabSample lab=sampleLab(coord,du,dv,normalize(n),cameraRelative,dFdx(cameraRelative),dFdy(cameraRelative),vec4(0.,0.,1.,1.),-1);
    vec4 texel=textureGrad(Sampler0,coord,du,dv);
#else
    vec4 texel=texture(Sampler0,uv);
#endif
#ifdef ALPHA_CUTOUT
#ifdef BLOCK_INPUT
    if (texel.a * tint.a < ALPHA_CUTOUT) discard;
#else
    if (texel.a < ALPHA_CUTOUT) discard;
#endif
#endif
#ifdef ACTOR_DATA
#ifdef LAB_TARGET
#ifdef LAB_PBR
    uint spec=packUnorm4x8(lab.spec);
    uint ao=uint(round(lab.ao*255.)) | (lab.flags<<8);
    uint ns=packUnorm4x8(vec4(encodeOct(lab.normal),0.,0.));
    details=vec4(spec&65535u,spec>>16,ao,ns)/65535.;
#else
    details=vec4(0.);
#endif
#endif
    motion = vec4(0.);
    reference = drawRef;
#ifdef MOTION_READ
    if (displacement.w>.999) motion = packMotion(displacement.xyz);
#endif
    // Low nibble zero distinguishes actors from all Sodium materials 1..15.
    result = vec4(encodeOct(n), round(level.x * 15.) * (16. / 255.), level.y);
#else
    vec3 shaded = mix(overlay.rgb, texel.rgb * tint.rgb, overlay.a);
#ifdef ACTOR_BLEND
    // Blended actor layers keep the sprite coverage so they composite over the base.
    result = vec4(shaded, texel.a * tint.a);
#else
    result = vec4(shaded, 1.);
#endif
#endif
}
