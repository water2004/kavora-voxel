#version 330 compatibility
in vec2 uv;
uniform sampler2D colortex0;
layout(location=0) out vec4 result;
void main() {
    vec3 c=texture(colortex0,uv).rgb;
    vec2 delta=uv-.5;
    result=vec4(c*(1.-.6*dot(delta,delta)),1.);
}
