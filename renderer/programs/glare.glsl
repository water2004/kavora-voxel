layout(binding=36,rgba16f) uniform writeonly image2D bloomImage;
layout(binding=37) uniform sampler2D bloomTex;
layout(binding=38,rgba16f) uniform writeonly image2D pyramidImage;
layout(binding=39) uniform sampler2D pyramidTex;
layout(binding=40,rgba16f) uniform writeonly image2D glareImage;
layout(binding=41) uniform sampler2D glareTex;

// Scatter a small, smoothly varying fraction of the incident signal. The
// same term is removed at the source before applying the display curve.
vec3 bloomFlux(vec3 x) {
    float y = luminance(x);
    return x*(y/(y+.155*quality.bloom_threshold));
}
