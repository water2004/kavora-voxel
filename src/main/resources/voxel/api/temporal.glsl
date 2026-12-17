#ifndef KV_TEMPORAL_GLSL
#define KV_TEMPORAL_GLSL

// The adapter supplies kvDepth (r32f) and kvMotion (rg16f). A TEMPORAL_HDR
// adapter also supplies kvColor (rgba16f) and kvReactive (r8). All are
// write-only images. No pack-specific buffers or descriptor slots here.
//
// Pack coordinates use a bottom-left origin. Depth is reversed, sky = 0.
// Motion is previous minus current position in render pixels, without jitter.
// Invalid samples have no reusable history. A zero velocity alone is valid.
ivec2 kvFramePixel(ivec2 pixel) {
    return ivec2(pixel.x, imageSize(kvDepth).y - 1 - pixel.y);
}

void kvStoreMotion(ivec2 pixel, float depth, vec2 velocity, bool valid) {
    ivec2 dst = kvFramePixel(pixel);
    imageStore(kvDepth, dst, vec4(depth));
    imageStore(kvMotion, dst, vec4(valid ? velocity * vec2(1.0, -1.0) : vec2(0.0), 0.0, 0.0));
}

#ifdef KV_TEMPORAL_HDR
// Scene-linear color before exposure, bloom, tonemapping, hands and GUI.
// Reactivity is in [0,1], higher values reduce reliance on the previous frame.
void kvStoreFrame(ivec2 pixel, vec3 hdr, float depth, vec2 velocity, float reactive, bool valid) {
    kvStoreMotion(pixel, depth, velocity, valid);
    ivec2 dst = kvFramePixel(pixel);
    imageStore(kvColor, dst, vec4(max(hdr,vec3(0.0)), 1.0));
    imageStore(kvReactive, dst, vec4(valid ? reactive : 1.0));
}
#endif
#endif
