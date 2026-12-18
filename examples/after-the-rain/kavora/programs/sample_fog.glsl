layout(binding=55) uniform sampler3D fogVolume;

vec4 sampleFog(vec2 uv, float distanceToEye) {
    float slices = float(textureSize(fogVolume, 0).z);
    float end = sqrt(clamp(distanceToEye / fogLimit, 0.0, 1.0)) * slices;
    vec4 fog = textureLod(fogVolume, vec3(uv, (end - 0.5) / slices), 0.0);
    return mix(vec4(0.0, 0.0, 0.0, 1.0), fog, min(1.0, end * end));
}
