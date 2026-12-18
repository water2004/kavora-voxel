#include "address.glsl"
layout(binding=47) uniform usampler3D reservoir;
layout(binding=41) uniform sampler2D basins;
layout(binding=43) uniform sampler2D rings;

vec2 tileUV(vec3 pos) {
    return (vec2(viewOrigin.xz & 15) + pos.xz) / 16.0;
}

vec3 poolNormal(vec3 pos, float distanceToEye) {
    if (rain <= 0.001) return vec3(0.0, 1.0, 0.0);
    ivec2 roof = worldPrecipitation(ivec2(floor(pos.xz)));
    if (roof.y != 1 || pos.y + 0.025 < float(roof.x)) return vec3(0.0, 1.0, 0.0);
    vec2 slope = textureLod(rings, tileUV(pos) * 2.0, 0.0).xy;
    float strength = rain * (1.0 - smoothstep(3.0, 14.0, distanceToEye));
    return normalize(vec3(slope.x * strength, 1.0, slope.y * strength));
}

vec2 wetSurface(vec3 pos, vec4 face) {
    float up = face.g * 2.0 - 1.0;
    if (up < 0.98 || outdoors == 0.0) return vec2(0.0);
    ivec3 g = ivec3(floor(pos - vec3(0.0, 0.02, 0.0)));
    uvec2 block = worldCell(g);
    if (!worldResident(block)) return vec2(0.0);
    uvec2 record = texelFetch(reservoir, waterAddress(g), 0).rg;
    if (record.x != worldState(block) + 1u) return vec2(0.0);
    float amount = uintBitsToFloat(record.y);
    if (amount < 0.001) return vec2(0.0);

    vec3 margin = min(pos, vec3(worldExtent) - pos);
    float damp = amount * smoothstep(0.0, 4.0, min(margin.x, min(margin.y, margin.z)));
    bool flatTop = abs(pos.y - float(g.y + 1)) < 0.025;
    bool solid = stateHas(worldState(block), STATE_SOLID_RENDER);
    float capacity = worldFaceAttribute(block, 1, KV_ATTR_POOL);
    float height = textureLod(basins, tileUV(pos), 0.0).r;
    float level = damp * (0.32 + 0.38 * capacity);
    float fill = smoothstep(height - 0.07, height + 0.07, level);
    return vec2(damp, flatTop && solid ? damp * capacity * fill : 0.0);
}
