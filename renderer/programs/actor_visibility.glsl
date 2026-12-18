#include "api/shadow.glsl"
layout(binding=KV_BIND_ACTOR_DEPTH) uniform sampler2D actorSun;
float actorVisibility(vec3 p, vec3 n, vec3 L) {
    vec3 d = p-eye;
    if (shadowView.valid==0 || dot(d,d) >= 14.*14.) return 1.;
    vec2 lateral = vec2(L.y,-L.x);
    vec3 clip = (shadowView.projection*vec4(d,1.)).xyz;
    vec2 size = vec2(textureSize(actorSun,0));
    vec2 xy = (clip.xy*.5+.5)*size-.5;
    if (any(lessThan(xy,vec2(0.))) || any(greaterThanEqual(xy,size-1.))) return 1.;
    ivec2 at = ivec2(floor(xy));
    vec2 f = fract(xy);
    float receiver = (clip.z-.5)*shadowView.depth + .021;
    float ndl = dot(n,L);
    vec2 slope = vec2(dot(n.xy,lateral),n.z) * (sign(ndl)/max(.2,abs(ndl)));
    float shaded = 0.;
    for (int i=0;i<4;i++) {
        ivec2 delta = ivec2(i&1,i>>1);
        float depth = texelFetch(actorSun,at+delta,0).r;
        float blocker = (depth-.5)*shadowView.depth;
        vec2 uv = vec2(delta)-f;
        float plane = receiver - clamp(dot(uv,slope)*shadowView.texelSize,-.19,.19);
        vec2 weights = 1.-abs(uv);
        shaded += weights.x*weights.y*smoothstep(.0,.018,blocker-plane);
    }
    return 1.-shaded*(1.-smoothstep(10.,14.,length(d)));
}
