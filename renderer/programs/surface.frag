
#include "parameters.glsl"
layout(std140,binding=KV_BIND_CAMERA) uniform Camera {
#include "api/camera.glsl"
};
#include "api/view.glsl"
#include "overlap.glsl"
layout(binding=KV_BIND_OPAQUE_DEPTH) uniform sampler2D solidDepth;
layout(binding=KV_BIND_ATLAS) uniform sampler2D blockAtlas;
layout(location=0) in vec2 uv;
layout(location=1) flat in uvec3 material;
layout(location=3) flat in vec4 bounds;
layout(location=2) in vec3 relative;
layout(location=0) out uvec4 gbuffer;
layout(binding=KV_BIND_LAB_INDEX) uniform usampler2D u_LabIndex;
layout(binding=KV_BIND_LAB_PLANES) uniform sampler2D u_LabPlanes;
#define LAB_ATLAS blockAtlas
#include "api/lab_sample.glsl"

void main() {
    vec2 size = vec2(textureSize(blockAtlas,0));
    vec2 dx = dFdx(uv)*size, dy = dFdy(uv)*size;
    vec3 px=dFdx(relative), py=dFdy(relative);
    if (dot(relative,relative)<1.) discard;
    // HORIZON only consumes mesh pixels through gaps or in the overlap.
    // Testing the actual opaque depth keeps cutouts and unloaded chunks open.
    float z=texelFetch(solidDepth,ivec2(gl_FragCoord.xy),0).r;
    if (z>0. && terrainOverlap(kvViewPosition(gl_FragCoord.xy/vec2(viewSize),z))<=0.) discard;
    vec2 coord=uv;
    uint normalAo=0u, spec=0u, meta=material.x;
    if (material.z!=0u) {
        vec3 n=normalize(cross(px,py));
        if (dot(n,relative)>0.) n=-n;
        vec4 relief=vec4(shadowState.xy*quality.relief_shadow,quality.relief_depth,quality.normal_strength);
        LabSample lab=sampleLab(coord,dx/size,dy/size,n,relative,px,py,relief,int(material.z));
        meta |= lab.flags<<22;
        normalAo=packUnorm4x8(vec4(lab.normal*.5+.5,lab.ao));
        spec=packUnorm4x8(lab.spec);
    }
    vec2 lo = bounds.xy, hi = bounds.zw;
    vec2 major = dot(dx,dx)>dot(dy,dy) ? dx : dy;
    float spread = max(1.,length(major));
    float area = abs(dx.x*dy.y-dx.y*dy.x);
    float minor = max(1.,area/spread);
    bool oblique = spread>1.55*minor;
    float mip = max(0.,log2(max(minor,oblique ? .5*spread : spread))-.38);
    mip = min(mip,float(textureQueryLevels(blockAtlas)-1));
    vec2 border = min((hi-lo)*.5,.51*exp2(ceil(mip))/size);
    vec2 a = lo+border, b = hi-border;
    // Integrate the texel edge over the pixel only. When zoomed far
    // enough for a texel to cover several pixels its interior stays crisp.
    vec2 width = clamp(abs(dx)+abs(dy),vec2(.05),vec2(1.));
    vec2 tex = coord*size;
    vec2 at = (floor(tex)+.5+clamp((fract(tex)-.5)/width,vec2(-.5),vec2(.5)))/size;
    vec2 stepUv = oblique ? .25*major/size : vec2(0.);
    vec4 texel = textureLod(blockAtlas,clamp(at-stepUv,a,b),mip);
    if (oblique) texel = .5*(texel+textureLod(blockAtlas,clamp(at+stepUv,a,b),mip));
    uint kind = (material.x>>15)&15u;
    if (texel.a<(kind==4u ? .43 : .38)) discard;
    vec4 paint = unpackUnorm4x8(material.y);
    gbuffer = uvec4(packUnorm4x8(vec4(texel.rgb*paint.rgb,paint.a)),meta,normalAo,spec);
}
