// std140. Raw host observations. Phase, wetness, shadow and time
// integration policies are defined by the pack.
    float solarAngle;
    float precipitationStrength;
    float wallDelta;
    int worldWasEdited;
    vec4 endFlash;
    vec3 worldPosition; // XZ modulo 65536
    float gameSeconds;  // modulo 65536
