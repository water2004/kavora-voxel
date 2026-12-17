// std140. World axes, with integer origin for precision at large coordinates.
// Projection includes jitter. Window depth is reversed. Jitter is in bottom-left pixels.
    mat4 inverseVP;
    mat4 vp;
    mat4 previousVP;
    mat4 cameraProjection;
    mat4 viewRotation;
    ivec3 viewOrigin;
    int frameNumber;
    vec3 viewEye;
    int historyValid;
    vec3 viewDelta;
    float terrainDistance;
    vec4 jitterPixels; // current xy, previous zw
    ivec2 viewSize;
    ivec2 displaySize;
