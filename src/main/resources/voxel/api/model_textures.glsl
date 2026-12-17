#ifndef KV_MODEL_TEXTURES
#define KV_MODEL_TEXTURES
// Request the game's sampler names in modelTextures. For example
// actorTexture(draw,KV_TEXTURE_Sampler0) returns a one-based handle.
// A handle belongs to this frame only. Zero means missing or unsupported.
// Keep texture and sampler together for atlas mips, filtering and addressing.
#ifdef KV_MODEL_INDEXING
layout(set=1,binding=0) uniform sampler2D kvModelTextures[];
#define KV_MODEL_TEXTURE(handle) kvModelTextures[nonuniformEXT((handle)-1u)]
#endif

vec4 modelSampleLod(uint handle,vec2 uv,float lod,vec4 fallback) {
#ifdef KV_MODEL_INDEXING
    if (handle!=0u) return textureLod(KV_MODEL_TEXTURE(handle),uv,lod);
#endif
    return fallback;
}
ivec2 modelTextureSize(uint handle,int lod) {
#ifdef KV_MODEL_INDEXING
    if (handle!=0u) return textureSize(KV_MODEL_TEXTURE(handle),lod);
#endif
    return ivec2(0);
}
vec4 modelFetch(uint handle,ivec2 pixel,int lod,vec4 fallback) {
#ifdef KV_MODEL_INDEXING
    if (handle!=0u) return texelFetch(KV_MODEL_TEXTURE(handle),pixel,lod);
#endif
    return fallback;
}
#endif
