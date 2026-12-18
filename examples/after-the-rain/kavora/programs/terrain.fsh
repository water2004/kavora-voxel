#version 460 core
#include <sodium:chunk_material.glsl>
uniform sampler2D u_BlockTex;
layout(std140) uniform SceneParameters { vec4 climate; };
layout(location=0) in vec2 uv;
layout(location=1) in vec4 tint;
layout(location=2) in vec2 lightLevel;
layout(location=3) flat in uint flags;
layout(location=0) out vec4 color;
#ifdef TRANSPARENT
uniform sampler2D litGround;
#else
layout(location=4) in vec3 relativePosition;
layout(location=2) out vec4 rainFace;
layout(location=1) out vec4 surface;
#ifdef LAB_PBR
uniform sampler2D u_LabIndex;
#define LAB_ATLAS u_BlockTex
#include "api/lab_sample.glsl"
layout(location=3) out vec4 mapped;
#endif
#endif

void main() {
    vec2 coord = uv;
    vec2 du = dFdx(uv), dv = dFdy(uv);
#ifndef TRANSPARENT
    vec3 area = cross(dFdx(relativePosition), dFdy(relativePosition));
    vec3 n = area * inversesqrt(max(dot(area, area), 1e-24));
    if (dot(n, relativePosition) > 0.0) n = -n;
    rainFace = vec4(n * 0.5 + 0.5, 1.0);
#ifdef LAB_PBR
    LabSample m = sampleLab(coord, du, dv, n, relativePosition,
                            dFdx(relativePosition), dFdy(relativePosition));
    vec3 shading = (m.flags & 1u) != 0u ? m.normal : n;
    float polish = (m.flags & 2u) != 0u ? m.spec.r : 0.5;
    // Geometry normal remains in rainFace. A pore must not tilt the whole block.
    mapped = vec4(shading.xz * 0.5 + 0.5, polish, float(m.flags) / 255.0);
#endif
#endif
    vec4 t = textureGrad(u_BlockTex, coord, du, dv) * tint;
#ifdef CUTOUT
    if (t.a<_material_alpha_cutoff(flags)) discard;
#endif
    uint tag=(flags>>3u)&31u;
    float sky=lightLevel.y*climate.z;
    float light=max(sky,lightLevel.x);
    vec3 albedo=t.rgb*(.23+.77*light);
#ifdef TRANSPARENT
    vec2 pixel=gl_FragCoord.xy/vec2(textureSize(litGround,0));
    if (tag==1u) {
        // Sample the opaque lighting from before the translucent draw.
        vec3 bed=texture(litGround,pixel).rgb;
        vec3 water=mix(bed*vec3(.58,.82,.91),vec3(.08,.28,.36)*light,.68);
        albedo=mix(albedo,water,.66);
    }
    color=vec4(albedo,t.a);
#else
    color=vec4(albedo,1.);
    surface=vec4(lightLevel,float(tag)/31.,1.);
#endif
}
