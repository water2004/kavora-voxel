#ifndef VOXEL_EMISSION
#define VOXEL_EMISSION

// Weak decorative sources are largely self-luminous. Keep a continuous
// transition to torch-like output between game light levels 7 and 10.
float lampGain(float level) {
    return .035+.965*smoothstep(7./15.,10./15.,level);
}

float emitterRise(uint type) { return type==7u ? .15 : 0.; }

// The same finite emitter is evaluated at a surface, a probe or from
// an isolated brick. Only the quality of the visibility query changes.
const float LAMP_RADIUS = 14.;
float lampIntensity(float level,float r2) {
    float radius = min(LAMP_RADIUS,4.+level*15.);
    float edge = max(0.,1.-r2/(radius*radius));
    return 5.8*level*level*sqrt(level)*lampGain(level)*edge*edge/(r2+.38);
}

// The green channel of the animated fluid texture varies much more
// than its nearly constant red. Retain its spatial variation in the
// high-energy tail while preserving a red-orange mean for transport.
vec3 molten(vec3 albedo) {
    float g = albedo.g;
    float hot = saturate((g-.082)*4.1);
    return quality.emissive*vec3(1.38+4.95*g,.052+1.94*g+.88*hot,.016+.165*g+.48*hot*hot);
}
#endif
