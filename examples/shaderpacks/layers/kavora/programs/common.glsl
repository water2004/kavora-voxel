layout(local_size_x=8,local_size_y=8) in;
layout(std140,binding=KV_BIND_CAMERA) uniform Camera {
#include "api/camera.glsl"
};
layout(binding=KV_BIND_SCENE) uniform sampler2D sceneColor;
layout(binding=KV_BIND_DEPTH) uniform sampler2D sceneDepth;
layout(std140,binding=KV_BIND_CONTROLS) uniform Controls { vec4 policy; };

// Teaching example. Static world and infinitely distant sky only.
vec2 velocityAt(ivec2 p,float depth,out bool valid) {
    vec2 uv=(vec2(p)+.5)/vec2(viewSize);
    vec4 pos=inverseVP*vec4(uv*2.-1.,depth,1.);
    vec4 prev=previousVP*vec4(pos.xyz+viewDelta*pos.w,pos.w);
    vec2 pixels=(prev.xy/max(prev.w,1e-6)*.5+.5-uv)*vec2(viewSize)
              +jitterPixels.zw-jitterPixels.xy;
    valid=previousFrameAvailable!=0 && prev.w>0. && all(lessThan(abs(pixels),vec2(viewSize)));
    return pixels;
}
vec3 linearScene(ivec2 p) {
    return pow(max(texelFetch(sceneColor,p,0).rgb,vec3(0.)),vec3(2.2));
}
