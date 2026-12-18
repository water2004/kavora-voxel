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
layout(location=1) out vec4 surface;
#endif

void main() {
    vec4 t=texture(u_BlockTex,uv)*tint;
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
