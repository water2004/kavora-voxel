#ifndef LATTICE_NOISE_GLSL
#define LATTICE_NOISE_GLSL

// Four lattice corners at once. Keep world XZ and wind periodic over 65536 m.
vec4 cloudHash(ivec3 cell, int period) {
    uvec4 x = uvec4(cell.x + ivec4(0, 1, 0, 1)) & uint(period - 1);
    uvec4 z = uvec4(cell.z + ivec4(0, 0, 1, 1)) & uint(period - 1);
    uvec4 n = x * 0x73b48d13u ^ z * 0x8da6b343u ^ uint(cell.y) * 0xd8163841u;
    n = (n ^ (n >> 16)) * 0x7feb352du;
    return vec4(n ^ (n >> 13)) * (1.0 / 4294967296.0);
}

float cloudNoise(vec3 p, int period, bool volume) {
    ivec3 i = ivec3(floor(p));
    vec3 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    vec4 v = cloudHash(i, period);
    if (volume) v = mix(v, cloudHash(i + ivec3(0, 1, 0), period), f.y);
    vec2 columns = mix(v.xz, v.yw, f.x);
    return mix(columns.x, columns.y, f.z);
}

#endif
