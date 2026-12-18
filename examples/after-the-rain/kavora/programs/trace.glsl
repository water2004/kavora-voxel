layout(std430, binding=45) readonly buffer Colors { vec4 palette[]; };

bool hitsShape(uint id, vec3 localStart, vec3 inv, float lo, float hi) {
    if (stateHas(id, STATE_AIR)) return false;
    if (stateHas(id, STATE_SOLID_RENDER)) return true;
    uvec2 range = worldStates[id].shapes.xy;
    for (uint i = 0u; i < range.y; ++i) {
        BlockBounds box = stateBounds(range, i);
        vec3 a = (box.lo - localStart) * inv;
        vec3 b = (box.hi - localStart) * inv;
        vec3 enter = min(a, b), leave = max(a, b);
        float front = max(lo, max(enter.x, max(enter.y, enter.z)));
        float back = min(hi, min(leave.x, min(leave.y, leave.z)));
        if (back > front) return true;
    }
    return false;
}

vec3 worldReflection(vec3 start, vec3 r, vec3 sky) {
    ivec3 cell = ivec3(floor(start));
    ivec3 stepDir = ivec3(mix(vec3(-1.0), vec3(1.0), greaterThanEqual(r, vec3(0.0))));
    vec3 inv = vec3(stepDir) / max(abs(r), vec3(1e-6));
    vec3 first = vec3(cell + max(stepDir, ivec3(0)));
    vec3 next = (first - start) * inv;
    float entry = 0.0;
    while (entry < 24.0) {
        uvec2 block = worldCell(cell);
        if (!worldResident(block)) break;
        float exitT = min(next.x, min(next.y, next.z));
        uint id = worldState(block);
        if (exitT > entry && hitsShape(id, start - vec3(cell), inv, entry, min(exitT, 24.0))) {
            vec4 m = palette[id];
            float ambient = 0.12 + 0.55 * smoothstep(-0.18, 0.3, sunXY.y);
            vec3 hit = m.rgb * (ambient + 3.5 * m.a);
            return mix(hit, sky, smoothstep(14.0, 24.0, entry));
        }
        // Move all tied axes at a corner. Every crossed plane advances.
        ivec3 axes = ivec3(lessThanEqual(next, vec3(exitT)));
        cell += axes * stepDir;
        next += vec3(axes) * abs(inv);
        entry = exitT;
    }
    return sky;
}
