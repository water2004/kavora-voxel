#version 460 core
#include <sodium:chunk_material.glsl>
uniform sampler2D u_BlockTex;
layout(std140) uniform SceneParameters { vec4 weather; };
layout(location=0) in vec2 uv;
layout(location=1) in vec4 tint;
layout(location=2) in vec2 lightLevel;
layout(location=3) flat in uint flags;
layout(location=0) out vec4 color;
#ifdef TRANSPARENT
uniform sampler2D litBase;
#else
layout(location=1) out float skyLight;
#endif

void main() {
    vec4 texel=texture(u_BlockTex,uv)*tint;
#ifdef CUTOUT
    if (texel.a<_material_alpha_cutoff(flags)) discard;
#endif
    float sky=lightLevel.y*mix(.3,1.,weather.z)*(1.-.35*weather.y);
    vec3 lit=texel.rgb*(.18+.82*max(sky,lightLevel.x));
#ifdef TRANSPARENT
    vec2 pixel=gl_FragCoord.xy/vec2(textureSize(litBase,0));
    vec3 transmitted=texture(litBase,pixel).rgb;
    color=vec4(mix(transmitted,lit,.7),texel.a);
#else
    color=vec4(lit,1.);
    skyLight=sky;
#endif
}
