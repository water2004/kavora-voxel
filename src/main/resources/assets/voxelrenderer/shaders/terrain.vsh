#version 460 core
// Sodium supplies the mesh decoder and the current camera matrices at run time.
#include <sodium:globals.glsl>
#include <sodium:chunk_vertex.glsl>

layout(push_constant) uniform Region {
    vec3 cameraRelative;
    int elapsedMs;
    uint regionIndex;
};
uniform isamplerBuffer u_SectionTimeInfo;
uniform sampler2D u_LightTex;

layout(location=0) out vec3 position;
layout(location=1) out vec2 atlasUV;
layout(location=2) out vec4 tint;
layout(location=3) out vec2 illumination;
layout(location=4) flat out uint surface;
layout(location=5) flat out float arrival;
layout(location=6) out float bakedShade;

void main() {
    _vert_init();
    // Region dimensions in this vertex format are 8 by 4 by 8 sections.
    vec3 tile = vec3(_draw_id / 32u, _draw_id % 4u, (_draw_id / 4u) % 8u);
    position = cameraRelative + tile * 16. + _vert_position;
    gl_Position = u_ProjectionMatrix * (u_ModelViewMatrix * vec4(position, 1.));
    atlasUV = _vert_tex_diffuse_coord + u_TexCoordShrink * _vert_tex_diffuse_coord_bias;
    illumination = clamp((_vert_tex_light_coord * 256. - 8.) / 240., 0., 1.);
    tint = _vert_color * texelFetch(u_LightTex, ivec2(0), 0);
    uint encoded = (a_Position.x >> 30u) | ((a_Position.y >> 30u) << 2u);
    bakedShade = 1.-float(encoded)*.05;
    tint.rgb = min(vec3(1.),tint.rgb/bakedShade);
    surface = _material_params >> 3;
    int installed = texelFetch(u_SectionTimeInfo, int(regionIndex * 256u + _draw_id)).r;
    arrival = installed < 0 ? 1. : clamp(float(elapsedMs - installed) * u_FadePeriodInv, 0., 1.);
}
