layout(std140,binding=KV_BIND_CAMERA) uniform Camera {
#include "api/camera.glsl"
};
layout(push_constant) uniform Direction { vec2 sun; } pc;
#include "sun.glsl"
layout(location=0) out vec2 uv;
layout(location=1) flat out uint handle;
layout(location=2) flat out float cutoff;
#ifdef DYNAMIC
#include "api/actors.glsl"
#else
#include "api/terrain.glsl"
#endif

void main() {
    gl_Position=vec4(0.,0.,-1.,1.);
    uint index=uint(gl_InstanceIndex);
    uint corner=uint(gl_VertexIndex);
#ifdef DYNAMIC
    uint lo=0u, hi=actorCounts.x;
    while (lo+1u<hi) {
        uint mid=(lo+hi)/2u;
        if (actorDraw(mid).firstTriangle<=index) lo=mid;
        else hi=mid;
    }
    ActorDraw draw=actorDraw(lo);
    if ((draw.flags&(DRAW_BLEND|DRAW_OUTLINE|DRAW_SECONDARY))!=0u) return;
    uvec3 ids=triangleVertices(draw,index-draw.firstTriangle);
    ActorVertex v=actorVertex(ids[corner]);
    vec3 relative=v.position;
    handle=actorTexture(lo,KV_TEXTURE_Sampler0);
    cutoff=max(draw.cutoff,0.);
#else
    ivec3 section;
    uint layer;
    if (!terrainQuad(index,section,layer) || layer==TERRAIN_TRANSLUCENT) return;
    TerrainVertex v=terrainVertex(index,corner^(corner>>1u));
    vec3 relative=vec3(section*16-viewOrigin)+v.position-viewEye;
    handle=0u;
    cutoff=layer==TERRAIN_CUTOUT ? .45 : 0.;
#endif
    uv=v.uv;
    gl_Position=vec4(sunClip(relative,pc.sun),1.);
}
