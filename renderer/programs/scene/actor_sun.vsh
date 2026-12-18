#version 460 core
#include <minecraft:dynamictransforms.glsl>
layout(location=0) in vec3 Position;
#ifdef ALPHA_CUTOUT
layout(location=1) in vec4 Color;
layout(location=2) in vec2 UV0;
layout(location=0) out vec2 uv;
layout(location=1) out float alpha;
#endif

void main() {
    gl_Position = ModelViewMat * vec4(Position,1.);
#ifdef ALPHA_CUTOUT
    uv = UV0;
    alpha = Color.a;
#endif
}
