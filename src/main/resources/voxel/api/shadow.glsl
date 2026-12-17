// Orthographic projection of submitted geometry, in camera-relative world axes.
// Z is reversed window depth. A zero valid flag means the depth view is absent.
layout(std140,binding=KV_INPUT_SHADOW_VIEW) uniform ShadowView {
    mat4 projection;
    float width;
    float depth;
    float texelSize;
    int valid;
} shadowView;
