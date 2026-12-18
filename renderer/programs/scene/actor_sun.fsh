#version 460 core
#ifdef ALPHA_CUTOUT
uniform sampler2D Sampler0;
layout(location=0) in vec2 uv;
layout(location=1) in float alpha;
#endif

void main() {
#ifdef ALPHA_CUTOUT
    float a = texture(Sampler0,uv).a;
#ifdef BLOCK_INPUT
    a *= alpha;
#endif
    if (a < ALPHA_CUTOUT) discard;
#endif
}
