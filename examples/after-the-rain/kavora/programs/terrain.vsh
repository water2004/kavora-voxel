#version 460 core
#include <sodium:globals.glsl>
#include <sodium:chunk_vertex.glsl>
layout(push_constant) uniform Region {
    vec3 cameraRelative;
    int elapsedMs;
    uint regionIndex;
};
layout(location=0) out vec2 uv;
layout(location=1) out vec4 tint;
layout(location=2) out vec2 lightLevel;
layout(location=3) flat out uint flags;
layout(location=4) out vec3 relativePosition;

void main() {
    _vert_init();
    vec3 tile=vec3(_draw_id/32u,_draw_id%4u,(_draw_id/4u)%8u);
    vec3 p=cameraRelative+tile*16.+_vert_position;
    relativePosition = p;
    gl_Position=u_ProjectionMatrix*(u_ModelViewMatrix*vec4(p,1.));
    uv=_vert_tex_diffuse_coord+u_TexCoordShrink*_vert_tex_diffuse_coord_bias;
    tint=_vert_color;
    lightLevel=clamp((_vert_tex_light_coord*256.-8.)/240.,0.,1.);
    flags=_material_params;
}
