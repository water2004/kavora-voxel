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

vec2 encodeNormal(vec3 n) {
    vec2 e = n.xy / dot(abs(n), vec3(1.));
    if (n.z < 0.) e = (1. - abs(e.yx)) * mix(vec2(-1.), vec2(1.), greaterThanEqual(e, vec2(0.)));
    return .5 + e * .5;
}

void main() {
    // Differentiate within the primitive, before alpha testing. Adjacent leaves
    // and stair silhouettes need not belong to the same triangle or even block.
    vec3 n = normalize(cross(dFdx(position), dFdy(position)));
    if (dot(position, n) > 0.) n = -n;
    vec2 du = dFdx(atlasUV), dv = dFdy(atlasUV);
    vec2 pixel = atlasUV / u_TexelSize;
    vec2 footprint = max(fwidth(pixel), vec2(1e-5));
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
    uint packed = id | (uint(round(ao*15.))<<4u);
    material = vec4(encodeNormal(n), float(packed)/255., illumination.y);
#endif
}
