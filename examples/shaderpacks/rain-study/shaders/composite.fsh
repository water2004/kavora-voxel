#version 330 compatibility
#include "/lib/grade.glsl"
uniform sampler2D colortex0;
uniform sampler2D depthtex0;
uniform float rainStrength;
in vec2 uv;
/* RENDERTARGETS: 0 */
layout(location=0) out vec4 color;
void main(){
    vec3 c=texture(colortex0,uv).rgb;
    bool sky=texture(depthtex0,uv).r>=1.;
    color=vec4(softLight(c,sky,rainStrength),1.);
}
