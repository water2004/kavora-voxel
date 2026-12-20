#version 460 core
uniform sampler2D Sampler0;
uniform sampler2D Sampler2;
struct Lamp { vec4 centerLevel; vec4 colorRadius; };
layout(std140) uniform HeldLights { Lamp lamps[2]; float handLight; };

layout(location=0) in vec3 cameraRelative;
layout(location=1) in vec4 tint;
layout(location=2) in vec2 uv;
layout(location=3) in vec2 level;
layout(location=4) in vec3 normal;
layout(location=5) in vec4 overlay;
layout(location=0) out vec4 result;

void main() {
    vec4 texel = texture(Sampler0,uv);
#ifdef ALPHA_CUTOUT
    if (texel.a < ALPHA_CUTOUT) discard;
#endif
    vec3 albedo = mix(overlay.rgb,texel.rgb*tint.rgb,overlay.a);
    // A surviving cutout owns the pixel. Only a blending pipeline turns
    // fractional coverage into premultiplied colour in the hand layer.
    float coverage=1.;
#ifdef HAND_BLEND
    coverage=texel.a*tint.a;
#endif
    vec3 ambient = texelFetch(Sampler2,ivec2(round(15.*level)),0).rgb;
    if (max(lamps[0].centerLevel.w,lamps[1].centerLevel.w)<=0.) {
#ifdef HAND_DATA
        result = vec4(albedo*albedo*ambient*ambient,1.);
#else
        result = vec4(albedo*ambient,coverage);
#endif
        return;
    }
    vec3 n = gl_FrontFacing ? normal : -normal;
    vec3 irradiance = vec3(0.), glow = vec3(0.);
    for (int i=0;i<2;i++) {
        vec4 lamp = lamps[i].centerLevel;
        if (lamp.w<=0.) continue;
        vec4 power = lamps[i].colorRadius;
        vec3 delta = lamp.xyz-cameraRelative;
        float r2 = dot(delta,delta);
        float wrap = max(0.,.25+.75*dot(n,delta)*inversesqrt(r2+.01));
        float strength = lamp.w*lamp.w*sqrt(lamp.w)*(.035+.965*smoothstep(7./15.,10./15.,lamp.w));
        vec3 flux = strength*power.rgb;
        irradiance += handLight*flux*(.24+.91*wrap)/(.25+r2);
        // Vanilla hand sprites have no emission mask. Preserve dark handles
        // and let the brightest texels near the source carry the core.
        float extent = .22+power.w;
        float local = 1.-smoothstep(extent*extent,4.*extent*extent,r2);
        float bright = smoothstep(.55,.93,max(albedo.r,max(albedo.g,albedo.b)));
        glow += local*bright*flux;
    }
    vec3 lit = albedo*albedo*(ambient*ambient+irradiance);
    vec3 hdr = lit+glow*(2.+5.*albedo*albedo);
#ifdef HAND_DATA
    result = vec4(hdr,1.);
#else
    result = vec4(sqrt(hdr*(1.+.1*hdr)/(1.+hdr)),coverage);
#endif
}
