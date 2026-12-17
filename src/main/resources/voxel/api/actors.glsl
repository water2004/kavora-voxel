#ifndef KV_ACTORS
#define KV_ACTORS
// Each stream is a complete snapshot of this frame, including an empty frame.
// Positions are deformed, camera-relative, in world axes before the vertex
// shader. First-person vertices already include the independent HUD bob.
// Identifiers compare against KV_ID("namespace:path"). Zero means unavailable.
// Optional flat inputs on scene actor/hand programs mirror this record:
// uint ObjectRef = draw index + 1 (0 for unclassified vertices)
// uvec4 ObjectInfo = owner, type, item, display
// uvec4 ObjectKey = key
// uvec4 ObjectMaterial = textureId, pipeline, flags, floatBitsToUint(cutoff)
// Only ObjectRef requires the corresponding scene mesh import. Match by
// attribute name and use flat interpolation to preserve integer identities.
const uint OWNER_NONE=0u, OWNER_ENTITY=1u, OWNER_BLOCK_ENTITY=2u;
// BATCH denotes a raw RenderTypeFeatureRenderer batch with no supported submit metadata.
const uint FEATURE_BATCH=0u, FEATURE_MODEL=1u, FEATURE_BLOCK=2u, FEATURE_ITEM=3u, FEATURE_CUSTOM=4u, FEATURE_MOVING_BLOCK=5u;
const uint DRAW_BLEND=1u, DRAW_CULL=2u, DRAW_OUTLINE=4u, DRAW_CUTOUT=8u, DRAW_SECONDARY=16u;
const uint ATTR_COLOR=1u, ATTR_UV=2u, ATTR_OVERLAY=4u, ATTR_LIGHT=8u, ATTR_NORMAL=16u;
const uint TRIANGLES=1u, QUADS=2u, TRIANGLE_STRIP=3u, TRIANGLE_FAN=4u;
struct ActorDraw {
    uint firstVertex, vertices, firstTriangle, topology;
    uint owner, type, item, display; // ItemDisplayContext id
    uvec4 key; // UUID low to high, or packed BlockPos in xy
    uint textureId, pipeline, flags;
    float cutoff; // negative for a non-numeric alpha test
};
uint actorFeature(ActorDraw d) { return (d.flags>>8u)&255u; }
uint actorAttributes(ActorDraw d) { return d.flags>>16u; }
ivec3 actorBlockPos(ActorDraw d) {
    return ivec3(int(d.key.y)>>6, int(d.key.x<<20u)>>20, int((d.key.y<<26u)|((d.key.x>>12u)<<6u))>>6);
}
uint triangleCount(ActorDraw d) {
    return d.topology==QUADS ? d.vertices/2u : d.topology==TRIANGLES ? d.vertices/3u : d.vertices-2u;
}
// Primitive index is local to the draw. Indices address the stream directly.
uvec3 triangleVertices(ActorDraw d,uint i) {
    uvec3 v;
    if (d.topology==QUADS) v=4u*(i>>1u)+((i&1u)==0u?uvec3(0,1,2):uvec3(2,3,0));
    else if (d.topology==TRIANGLES) v=3u*i+uvec3(0,1,2);
    else if (d.topology==TRIANGLE_STRIP) v=i+((i&1u)==0u?uvec3(0,1,2):uvec3(1,0,2));
    else v=uvec3(0,i+1u,i+2u);
    return d.firstVertex+v;
}
struct ActorVertex {
    vec3 position;
    vec4 color;
    vec2 uv;
    uvec2 overlay, light;
    vec3 normal;
};
uvec2 actorPair(uint p) { return uvec2(p&65535u,p>>16u); }
#define KV_DRAW(w,i) ActorDraw(w[i],w[i+1u],w[i+2u],w[i+3u],w[i+4u],w[i+5u],w[i+6u],w[i+7u], \
    uvec4(w[i+8u],w[i+9u],w[i+10u],w[i+11u]),w[i+12u],w[i+13u],w[i+14u],uintBitsToFloat(w[i+15u]))
#define KV_VERTEX(w,i) ActorVertex(uintBitsToFloat(uvec3(w[i],w[i+1u],w[i+2u])),unpackUnorm4x8(w[i+3u]), \
    uintBitsToFloat(uvec2(w[i+4u],w[i+5u])),actorPair(w[i+6u]),actorPair(w[i+7u]),unpackSnorm4x8(w[i+8u]).xyz)

#ifdef KV_INPUT_SCENE_ACTORS
layout(std430,binding=KV_INPUT_SCENE_ACTORS) readonly buffer ActorFrame {
    uvec4 actorCounts; // draws, vertices, triangles, draw word offset within actorWords
    uint actorWords[];
};
ActorDraw actorDraw(uint index) { uint i=actorCounts.w+(16u+KV_MODEL_CHANNELS)*index; return KV_DRAW(actorWords,i); }
uint actorTexture(uint draw,uint channel) {
    if (draw>=actorCounts.x || channel>=KV_MODEL_CHANNELS) return 0u;
    return actorWords[actorCounts.w+(16u+KV_MODEL_CHANNELS)*draw+16u+channel];
}
ActorVertex actorVertex(uint index) { uint i=9u*index; return KV_VERTEX(actorWords,i); }
#endif
#ifdef KV_INPUT_SCENE_HANDS
layout(std430,binding=KV_INPUT_SCENE_HANDS) readonly buffer ViewModelFrame {
    uvec4 handCounts;
    mat4 handVP; // handVP * vec4(handVertex(i).position,1), no world jitter
    uint handWords[];
};
ActorDraw handDraw(uint index) { uint i=handCounts.w+(16u+KV_MODEL_CHANNELS)*index; return KV_DRAW(handWords,i); }
uint handTexture(uint draw,uint channel) {
    if (draw>=handCounts.x || channel>=KV_MODEL_CHANNELS) return 0u;
    return handWords[handCounts.w+(16u+KV_MODEL_CHANNELS)*draw+16u+channel];
}
ActorVertex handVertex(uint index) { uint i=9u*index; return KV_VERTEX(handWords,i); }
#endif
#undef KV_DRAW
#undef KV_VERTEX
#endif
