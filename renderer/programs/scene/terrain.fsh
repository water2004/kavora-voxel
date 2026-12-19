#version 460 core
#include <sodium:globals.glsl>
#include "texel.glsl"

uniform sampler2D u_BlockTex;
layout(location=0) in vec3 position;
layout(location=1) in vec2 atlasUV;
layout(location=2) in vec4 tint;
layout(location=3) in vec2 illumination;
layout(location=4) flat in uint surface;
layout(location=5) flat in float arrival;
layout(location=6) in float bakedShade;
layout(location=0) out vec4 albedo;
layout(location=1) out vec4 material;
#ifdef LAB_PBR
uniform usampler2D u_LabIndex;
uniform sampler2D u_LabPlanes;
layout(location=7) flat in int labId;
#ifndef TRANSPARENT
layout(std140) uniform ReliefLight { vec4 reliefLight; };
#endif
#define LAB_ATLAS u_BlockTex
#include "api/lab_sample.glsl"
layout(location=2) out vec4 details;
#endif

vec2 encodeNormal(vec3 n) {
    vec2 e = n.xy / dot(abs(n), vec3(1.));
    if (n.z < 0.) e = (1. - abs(e.yx)) * mix(vec2(-1.), vec2(1.), greaterThanEqual(e, vec2(0.)));
    return .5 + e * .5;
}

void main() {
    // Differentiate within the primitive, before alpha testing. Adjacent leaves
    // and stair silhouettes need not belong to the same triangle or even block.
    vec3 dx = dFdx(position), dy = dFdy(position);
    vec3 n = normalize(cross(dx,dy));
    if (dot(position, n) > 0.) n = -n;
    vec2 du = dFdx(atlasUV), dv = dFdy(atlasUV);
    vec2 coord=atlasUV;
    bool mapped = false;
#ifdef LAB_PBR
    vec3 light=vec3(0.);
#ifndef TRANSPARENT
    light=reliefLight.xyz;
#endif
    LabSample lab = sampleLab(coord,du,dv,n,position,dx,dy,light,labId);
    mapped = (lab.flags&1u)!=0u;
    uint spec = packUnorm4x8(lab.spec);
    uint aoFlags = uint(round(lab.ao*255.)) | (lab.flags<<8);
    uint ns = packUnorm4x8(vec4(encodeNormal(lab.normal),0.,0.));
    details = vec4(spec&65535u,spec>>16,aoFlags,ns)/65535.;
#ifdef TRANSPARENT
    details.a=1.;
    n=lab.normal;
#endif
#endif
    vec2 pixel = coord / u_TexelSize;
    vec2 texel = filteredTexel(pixel,(abs(du)+abs(dv))/u_TexelSize);
    vec4 tex = textureGrad(u_BlockTex, texel * u_TexelSize, du, dv) * tint;
    if (arrival < 1. && arrival < fract(dot(floor(gl_FragCoord.xy), vec2(.75487767, .56984029)))) discard;
#ifdef TRANSPARENT
    if (tex.a < .01) discard;
    uint id = surface == 0u ? 14u : surface;
    albedo = tex;
    material = vec4(encodeNormal(n), float(id)/255., 1.);
#else
#ifdef CUTOUT
    if (tex.a < .5) discard;
#endif
    // Non-model terrain comes from the fluid renderer. Solid lava and
    // translucent water do not share the block-model material byte.
    uint id = surface == 0u ? 15u : surface;
    albedo = vec4(tex.rgb, illumination.x * (240./255.));
    // Keep residual vertex AO separate from the cardinal face multiplier.
    float cardinal = dot(n*n,vec3(.6,n.y>0. ? 1. : .5,.8));
    float ao = min(1.,bakedShade/cardinal);
    uint packed = (id & 15u) | (uint(round(ao*15.))<<4u);
    uint sky = (uint(round(illumination.y*63.))<<2u) | (id>>4u);
#ifndef CUTOUT
    if (!mapped && addRelief(u_BlockTex,n,id,du,dv,dx,dy,atlasUV)) sky |= 2u;
#endif
    material = vec4(encodeNormal(n), float(packed)/255., float(sky)/255.);
#endif
}
