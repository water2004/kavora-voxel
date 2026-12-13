#version 460 core
uniform sampler2D Sampler0;
layout(location=0) in vec3 cameraRelative;
layout(location=1) in vec4 tint;
layout(location=2) in vec2 uv;
layout(location=3) in vec2 level;
layout(location=4) in vec3 normal;
layout(location=5) in vec4 overlay;
layout(location=0) out vec4 result;
#ifdef ACTOR_DATA
layout(location=1) out vec4 motion;
#endif
#ifdef MOTION_READ
layout(location=6) in vec4 displacement;
vec4 packMotion(vec3 v) {
    vec3 s = sign(v)*clamp(log2(1.+abs(v)*16384.)/16.,0.,1.);
    uvec3 q = uvec3(ivec3(round(s*vec3(511.,127.,511.))) + ivec3(512,128,512));
    uint extra = ((q.x>>8u) | ((q.z>>8u)<<2u))<<4u;
    return vec4(q.x&255u,q.y,extra,q.z&255u)/255.;
}
#endif

vec2 encodeOct(vec3 n) {
    vec2 e = n.xy / max(1e-10, dot(abs(n), vec3(1.)));
    if (n.z < 0.) e = (1. - abs(e.yx)) * mix(vec2(-1.), vec2(1.), greaterThanEqual(e, vec2(0.)));
    return e * .5 + .5;
}

void main() {
#ifdef ACTOR_DATA
    vec3 n = normal;
    vec3 face = cross(dFdx(cameraRelative), dFdy(cameraRelative));
    if (dot(n,n) < .0001) n = face;
    if (dot(n,cameraRelative) > 0.) n = -n;
#endif
    vec4 texel = texture(Sampler0, uv);
#ifdef ALPHA_CUTOUT
#ifdef BLOCK_INPUT
    if (texel.a * tint.a < ALPHA_CUTOUT) discard;
#else
    if (texel.a < ALPHA_CUTOUT) discard;
#endif
#endif
#ifdef ACTOR_DATA
    motion = vec4(0.);
#ifdef MOTION_READ
    if (displacement.w>.999) motion = packMotion(displacement.xyz);
#endif
    // Low nibble zero distinguishes actors from all Sodium materials 1..15.
    result = vec4(encodeOct(n), round(level.x * 15.) * (16. / 255.), level.y);
#else
    result = vec4(mix(overlay.rgb, texel.rgb * tint.rgb, overlay.a), 242. / 255.);
#endif
}
