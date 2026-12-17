#define HALO_REPLAY
layout(std430, binding=HALO_BUFFER) readonly buffer DirectionalSource { float halo[]; };

float responseAt(ivec2 p) {
    ivec2 size = imageSize(volumeImage);
    ivec2 q = clamp(p,ivec2(0),size-1);
    return halo[q.y*size.x+q.x];
}

// Captures use unjittered directions. Evaluate the fixed image at the
// raster sample for each frame of the TAA sequence.
float haloResponse() {
    vec2 pixel = vec2(gl_GlobalInvocationID.xy)
               + jitterPixels.xy*vec2(imageSize(volumeImage))/vec2(screen);
    ivec2 p = ivec2(floor(pixel));
    vec2 f = fract(pixel);
    return mix(mix(responseAt(p),responseAt(p+ivec2(1,0)),f.x),
               mix(responseAt(p+ivec2(0,1)),responseAt(p+ivec2(1,1)),f.x),f.y);
}
