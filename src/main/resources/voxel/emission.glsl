#ifndef VOXEL_EMISSION
#define VOXEL_EMISSION

// Weak decorative sources are largely self-luminous. Keep a continuous
// transition to torch-like output between game light levels 7 and 10.
float lampGain(float level) {
    return .035+.965*smoothstep(7./15.,10./15.,level);
}

// The green channel of the animated fluid texture varies much more
// than its nearly constant red. Retain its spatial variation in the
// high-energy tail while preserving a red-orange mean for transport.
vec3 molten(vec3 albedo) {
    float g = albedo.g;
    float hot = saturate((g-.082)*4.1);
    return vec3(1.38+4.95*g,.052+1.94*g+.88*hot,.016+.165*g+.48*hot*hot);
}
#endif
