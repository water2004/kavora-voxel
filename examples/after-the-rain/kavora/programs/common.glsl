layout(local_size_x=8,local_size_y=8) in;
layout(std140,binding=KV_BIND_CAMERA) uniform Camera {
#include "api/camera.glsl"
};
#include "api/view.glsl"
layout(std140,binding=KV_BIND_CONTROLS) uniform Settings {
    vec2 sunXY;
    float rain, outdoors;
    float mist, shafts, bloom, exposure;
    float grade, lesson, pad0, pad1;
    float solidValid, useMoving, reuse, pad2;
    float wet, stepSeconds, clockSeconds, flash;
    float faceReady, hasMeter, adaptation, haveMaps;
    vec3 skyProbe;
    float storm;
    float fogScale, fogActive, reflectionMode, streakScale;
};
layout(binding=KV_BIND_BASE) uniform sampler2D original;
layout(binding=KV_BIND_DEPTH) uniform sampler2D depthTex;

float luma(vec3 c) { return dot(c,vec3(.2126,.7152,.0722)); }
float evening() {
    return outdoors*(1.-rain)*(1.-smoothstep(.04,.48,abs(sunXY.y)));
}
vec3 linearize(vec3 c) { return pow(max(c,vec3(0.)),vec3(2.2)); }
vec3 encode(vec3 c) { return pow(max(c,vec3(0.)),vec3(1./2.2)); }
