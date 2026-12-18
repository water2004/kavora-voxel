#ifndef KV_RESOLVED_GLSL
#define KV_RESOLVED_GLSL
// A pack always works in scene coordinates. Only this boundary knows
// the native provider's image origin. No full-screen conversion pass.
layout(binding=KV_RESOLVED_BINDING) uniform sampler2D kvResolvedImage;
vec4 kvResolved(ivec2 p) {
    if (externalReconstruction!=0) p.y=textureSize(kvResolvedImage,0).y-1-p.y;
    return texelFetch(kvResolvedImage,p,0);
}
vec4 kvResolved(vec2 uv) {
    if (externalReconstruction!=0) uv.y=1.-uv.y;
    return textureLod(kvResolvedImage,uv,0.);
}
#endif
