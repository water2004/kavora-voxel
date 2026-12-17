// HeldLights packs a prefix table and unsized index lists. Addresses
// are word offsets, so the CPU can grow the light set without a shader cap.
layout(std430,binding=KV_BIND_LIGHTS) readonly buffer MovingEmitters { uint words[]; } movingData;

uvec2 movingRange(vec3 p) {
    ivec3 t=clamp(ivec3(floor(p)),ivec3(0),ivec3(127,63,127))>>3;
    int i=t.x+16*(t.z+16*t.y);
    return uvec2(movingData.words[i],movingData.words[i+1]);
}

vec4 movingRecord(uint i) {
    return uintBitsToFloat(uvec4(movingData.words[i],movingData.words[i+1],
            movingData.words[i+2],movingData.words[i+3]));
}
