#version 460 core
#include <sodium:globals.glsl>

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
uniform sampler2D u_LabIndex;
#define LAB_ATLAS u_BlockTex
#include "api/lab_sample.glsl"
layout(location=2) out vec4 details;
#endif

vec2 encodeNormal(vec3 n) {
    vec2 e = n.xy / dot(abs(n), vec3(1.));
    if (n.z < 0.) e = (1. - abs(e.yx)) * mix(vec2(-1.), vec2(1.), greaterThanEqual(e, vec2(0.)));
    return .5 + e * .5;
}

#if !defined(CUTOUT) && !defined(TRANSPARENT)
// A close-up height proxy for opaque, axis-aligned blocks. No CTM metadata
// required. Sample the live atlas at LOD 0 only under magnification. The one-texel
// gutter supplied by Stitcher covers the 2x2 footprint of ordinary block sprites.
bool addRelief(inout vec3 n, uint id, vec2 du, vec2 dv, vec3 dx, vec3 dy, vec2 pixel) {
    if (id!=1u && id!=11u && id!=12u && id!=13u && (id<19u || id>23u) &&
            id!=25u && id!=26u && id!=27u && id!=28u && id!=29u && id!=31u) return false;
    if (dot(abs(n),vec3(1.))>1.00001) return false;
    float extent = max(length(du/u_TexelSize),length(dv/u_TexelSize));
    if (extent>=.9) return false;
    float det = du.x*dv.y - du.y*dv.x;
    if (abs(det)<1e-20) return false;
    vec3 t = dx*dv.y-dy*du.y;
    vec3 b = dy*du.x-dx*dv.x;
    if (min(dot(t,t),dot(b,b))<1e-28) return false;
    t = normalize(t)*sign(det);
    b = normalize(b)*sign(det);
    // Gather order: (01,11,10,00). Smoothstep interpolation makes each
    // derivative settle continuously to zero at neighbouring texel centres.
    vec4 h = textureGather(u_BlockTex,atlasUV,1);
    vec2 f = fract(pixel-.5);
    vec2 w = f*f*(3.-2.*f);
    vec2 g = vec2(mix(h.z-h.w,h.y-h.x,w.y),mix(h.x-h.w,h.y-h.z,w.x))*6.*f*(1.-f);
    float strength = id==11u ? .14 : id==19u ? .40 : id==13u ? .24 : .30;
    if (id==12u || id==29u || (id>=20u && id<=26u)) strength = .095;
    float fade = 1.-smoothstep(.28,.9,extent);
    vec2 slope = clamp(g*strength,vec2(-.11),vec2(.11))*fade;
    n = normalize(n-t*slope.x-b*slope.y);
    return true;
}
#endif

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
    LabSample lab = sampleLab(coord,du,dv,n,position,dx,dy);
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
    vec2 footprint = max((abs(du)+abs(dv))/u_TexelSize, vec2(1e-5));
    // Reconstruct the integral of a box texel over the pixel at magnification.
    vec2 center = floor(pixel) + .5;
    vec2 weight = sign(pixel-center) * max(vec2(0.), .5 - (.5-abs(pixel-center))/footprint);
    vec2 texel = mix(center+weight, pixel, smoothstep(vec2(.6), vec2(1.), footprint));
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
    if (!mapped && addRelief(n,id,du,dv,dx,dy,pixel)) sky |= 2u;
#endif
    material = vec4(encodeNormal(n), float(packed)/255., float(sky)/255.);
#endif
}
