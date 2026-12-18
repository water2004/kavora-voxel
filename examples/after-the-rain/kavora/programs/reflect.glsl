vec3 skyReflection(vec3 r) {
    float elevation = sqrt(clamp(r.y, 0.0, 1.0));
    vec3 zenith = max(skyProbe, vec3(0.08, 0.13, 0.22));
    float daylight = smoothstep(-0.18, 0.25, sunXY.y);
    vec3 rim = mix(vec3(0.48, 0.61, 0.78), vec3(0.96, 0.45, 0.21), evening());
    vec3 sky = mix(rim, zenith, elevation) * (0.08 + 0.92 * daylight);
    return sky * (1.0 - 0.44 * rain - 0.25 * storm);
}

// A positive gap means the ray is behind the depth buffer at that UV.
bool screenGap(vec3 point, out vec2 uv, out float gap) {
    vec4 clip = vp * vec4(point, 1.0);
    if (clip.w <= 0.0) return false;
    uv = clip.xy / clip.w * 0.5 + 0.5;
    if (any(lessThanEqual(uv, vec2(0.0))) || any(greaterThanEqual(uv, vec2(1.0)))) return false;
    ivec2 p = ivec2(uv * vec2(viewSize));
    float z = texelFetch(depthTex, p, 0).r;
    if (z <= 0.0) {
        gap = -1e6;
    } else {
        vec2 center = (vec2(p) + 0.5) / vec2(viewSize);
        vec3 surface = kvViewPosition(center, z);
        gap = length(point - kvOpticalOffset()) - length(surface - kvOpticalOffset());
    }
    return true;
}

vec4 screenHit(vec3 start, vec3 r) {
    float nearT = 0.0;
    vec2 uv;
    float gap;
    for (int i = 0; i < 48; ++i) {
        float farT = nearT * 1.065 + 0.065;
        if (!screenGap(start + r * farT, uv, gap)) break;
        if (gap >= 0.0) {
            for (int j = 0; j < 5; ++j) {
                float mid = (nearT + farT) * 0.5;
                if (!screenGap(start + r * mid, uv, gap)) return vec4(0.0);
                if (gap < 0.0) nearT = mid;
                else farT = mid;
            }
            if (!screenGap(start + r * farT, uv, gap)) break;
            vec2 edge = min(uv, 1.0 - uv);
            float confidence = smoothstep(0.0, 0.055, min(edge.x, edge.y));
            confidence *= 1.0 - smoothstep(0.05, 0.22, gap);
            confidence *= 1.0 - smoothstep(14.0, 19.0, farT);
            vec3 hit = textureLod(original, uv, 0.0).rgb;
            return vec4(linearize(hit), confidence);
        }
        nearT = farT;
    }
    return vec4(0.0);
}
