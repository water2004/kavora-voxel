layout(std140,binding=KV_BIND_PARAMETERS) uniform Parameters {
    vec3 cloudPhase;  // wind-relative position modulo the erosion tile repeat
    float precipitationRadius;
    vec4 icePhaseUV;  // high weather origin and rotated cirrus lookup
    vec4 lightingScale; // sun, diffuse sky, lamps, indirect
    vec4 materialScale; // shadows, occlusion, emission, glass absorption
    vec4 skyScale;      // coverage (negative disables clouds), cloud shadow, galaxy, stars
    vec4 mistScale;     // density, shafts, wetness, ripples
    vec4 waterScale;    // waves, extinction, caustics, submerged shafts
    vec4 imageScale;    // EV, metering, bloom, vignette
    vec4 gradeScale;    // saturation, contrast, warmth, TAA
    vec4 framePolicy;   // feature flags, debug view, wind cycle, wind phase
    vec4 viewer;        // camera medium, night vision, darkness, blindness
    vec4 sunState;
    vec4 shadowState;
    float wetnessLevel,viewContinuous,temporalReuse,simulationDelta;
    float rayReuse,solarDelta,lightningFlash,biomeStrength;
    vec4 habitats[2];
    ivec4 cloudWindow[4]; // snapped XZ centre, signed scroll in cells
    vec4 cloudResidual[4]; // eye relative to centre, pitch, reciprocal
    uint cloudSeed;
    int cloudMode,cloudRelight;
    #define cloudQuality (cloudMode&3)
    #define cloudProbe ((cloudMode>>2)&15)
    #define responseMask (cloudMode>>6)
    float thunderLevel;
    vec4 weatherDrift;
};
