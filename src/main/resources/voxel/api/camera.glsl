    mat4 inverseVP;
    mat4 vp;
    mat4 previousVP;
    vec4 eyeHistory; // w: 0 cut, 1 continuous, -1 local edits (refresh GI)
    ivec4 originFrame;
    vec4 solarRain; // sun.xy, disc half-width, rain
    vec4 keyBeam; // shadow direction, skyView light index, strength
    vec4 deltaFar;
    vec4 positionTime;
    ivec4 sizeFlags;
    vec4 timing; // wall-clock dt, view continuity, simulation dt, actor shadow phase
    vec4 jitterPixels; // current xy, previous zw
    uvec4 weatherMask[11]; // two pairs of rain/snow column rows per vector
    vec4 endFlash; // End flash direction/strength, or Overworld wetness and inverse sky rotation (sin, cos)
    uvec4 editedPages[2];
