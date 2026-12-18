#version 460 core
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>

layout(location=0) in vec3 Position;
layout(location=1) in vec4 Color;
layout(location=2) in vec2 UV0;
#ifdef BLOCK_INPUT
layout(location=3) in ivec2 UV2;
#else
layout(location=3) in ivec2 UV1;
layout(location=4) in ivec2 UV2;
layout(location=5) in vec3 Normal;
#ifndef NO_OVERLAY
uniform sampler2D Sampler1;
#endif
#endif

#ifdef MOTION_READ
layout(location=6) in vec4 ObjectDelta;
layout(location=6) out vec4 displacement;
#endif
#ifdef ACTOR_DATA
layout(location=7) in uint ObjectRef;
layout(location=7) flat out uint drawRef;
#endif
invariant gl_Position;
layout(location=0) out vec3 cameraRelative;
layout(location=1) out vec4 tint;
layout(location=2) out vec2 uv;
layout(location=3) out vec2 level;
layout(location=4) out vec3 normal;
layout(location=5) out vec4 overlay;

void main() {
#ifdef ACTOR_DATA
    drawRef = ObjectRef;
#endif
#ifdef MOTION_READ
    displacement = ObjectDelta;
#endif
    cameraRelative = Position;
    normal = vec3(0.);
    overlay = vec4(1.);
#ifdef BLOCK_INPUT
    cameraRelative += ModelOffset;
#else
    normal = Normal;
#ifndef NO_OVERLAY
    overlay = texelFetch(Sampler1, UV1, 0);
#endif
#endif
    gl_Position = ProjMat * ModelViewMat * vec4(cameraRelative, 1.);
    tint = Color * ColorModulator;
    uv = UV0;
    level = clamp(vec2(UV2) / 240., 0., 1.);
}
