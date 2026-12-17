// HeldLights packs a prefix table and unsized index lists. Addresses
// are word offsets, so the CPU can grow the light set without a shader cap.
layout(std430,binding=KV_INPUT_SCENE_LIGHTS) readonly buffer MovingEmitters { uint words[]; } movingData;

uvec2 movingRange(vec3 p) {
    if (movingData.words.length()<2) return uvec2(0);
    ivec3 t=clamp(ivec3(floor(p)),ivec3(0),KV_SECTIONS*16-1)>>3;
    int i=t.x+2*KV_SECTIONS.x*(t.z+2*KV_SECTIONS.z*t.y);
    return uvec2(movingData.words[i],movingData.words[i+1]);
}

vec4 movingRecord(uint i) {
    return uintBitsToFloat(uvec4(movingData.words[i],movingData.words[i+1],
            movingData.words[i+2],movingData.words[i+3]));
}
