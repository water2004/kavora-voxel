// Near-field camera-submitted model shadows. Use the same snapped phase
// as the 16 texel/m orthographic map, after refining static contacts.
layout(binding=KV_BIND_ACTOR_DEPTH) uniform sampler2D actorSun;
float actorVisibility(vec3 p, vec3 n, vec3 L) {
    vec3 d = p-eye;
    if (actorShadowPhase < .5 || dot(d,d) >= 14.*14.) return 1.;
    uint code = uint(actorShadowPhase)-1u;
    vec2 phase = vec2(code & 1023u, code>>10u)/1024.;
    vec2 lateral = vec2(L.y,-L.x);
    vec2 xy = vec2(dot(d.xy,lateral),d.z)*16. + phase + 255.5;
    ivec2 at = ivec2(floor(xy));
    vec2 f = fract(xy);
    float receiver = dot(d,L) + .021;
    float ndl = dot(n,L);
    vec2 slope = vec2(dot(n.xy,lateral),n.z) * (sign(ndl)/max(.2,abs(ndl)));
    float shaded = 0.;
    for (int i=0;i<4;i++) {
        ivec2 delta = ivec2(i&1,i>>1);
        float depth = texelFetch(actorSun,at+delta,0).r;
        float blocker = (depth-.5)*128.;
        vec2 uv = vec2(delta)-f;
        float plane = receiver - clamp(dot(uv,slope)/16.,-.19,.19);
        vec2 weights = 1.-abs(uv);
        shaded += weights.x*weights.y*smoothstep(.0,.018,blocker-plane);
    }
    return 1.-shaded*(1.-smoothstep(10.,14.,length(d)));
}
