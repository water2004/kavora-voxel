// std140. Time of day and simulation time can advance independently.
    vec4 sunState;       // sun direction XY, angular radius, rain
    vec4 shadowState;    // projected light direction XY, lunar flag, weight
    vec4 endFlash;       // direction, intensity
    vec3 worldPosition;  // XZ modulo 65536 for procedural fields
    float gameSeconds;   // modulo 65536
    float wallDelta;
    float simulationDelta;
    float solarDelta;
    float wetnessLevel;
    int viewContinuous;
    int worldWasEdited;
    float actorShadowPhase;
    float solarAngle;
