#ifndef VOXEL_ATLAS
#define VOXEL_ATLAS
#include "texel.glsl"

// Direction.get3DDataValue: down, up, north, south, west, east.
int faceIndex(vec3 normal) {
    return abs(normal.y)>.5 ? int(normal.y>0.) :
        abs(normal.z)>.5 ? 2+int(normal.z>0.) : 4+int(normal.x>0.);
}

float pixelSpan(float range) {
    return range*(2.*length(inverseVP[1].xyz)/float(screen.y));
}

float atlasMip(vec2 extent,float span) {
    vec2 footprint = extent*vec2(textureSize(blockAtlas,0))*span;
    return clamp(log2(max(1.,max(footprint.x,footprint.y))),0.,float(textureQueryLevels(blockAtlas)-1));
}

vec4 sampleRegion(vec2 lo,vec2 hi,vec2 uv,float span) {
    float lod = atlasMip(hi-lo,span);
    vec2 size = vec2(textureSize(blockAtlas,0));
    vec2 margin = min((hi-lo)*.5,vec2(.51*exp2(ceil(lod)))/size);
    uv = filteredTexel(uv*size,(hi-lo)*size*span)/size;
    return textureLod(blockAtlas,clamp(uv,lo+margin,hi-margin),lod);
}

// Keep colour, height and tangent-space normals in the same face frame.
struct FaceFrame {
    vec2 lo,hi;
    vec2 st;
    vec3 t,b;
};
FaceFrame faceFrame(uint id,int face,vec3 local) {
    uvec2 packed = modelFace(id,face);
    vec2 f = face<2 ? local.xz : face<4 ? local.xy : local.zy;
    vec3 t = face<4 ? vec3(1.,0.,0.) : vec3(0.,0.,1.);
    vec3 b = face<2 ? vec3(0.,0.,1.) : vec3(0.,1.,0.);
    uint flags = modelOrientation(id,face);
    if ((flags&1u)!=0u) { f=f.yx; vec3 tmp=t; t=b; b=tmp; }
    if ((flags&2u)!=0u) { f.x=1.-f.x; t=-t; }
    if ((flags&4u)!=0u) { f.y=1.-f.y; b=-b; }
    return FaceFrame(unpackUnorm2x16(packed.x),unpackUnorm2x16(packed.y),f,t,b);
}

// A live column can use its observed biome tint even outside the game view.
vec4 faceColor(uint id,int face,FaceFrame f,vec2 uv,float span,vec3 tint) {
    vec4 rgba = sampleRegion(f.lo,f.hi,uv,span);
    if (modelTinted(id,face)) rgba.rgb *= tint;
    if (face>=2 && modelHasOverlay(id)) {
        uvec2 overlay = modelOverlay(id);
        vec2 lo = unpackUnorm2x16(overlay.x), hi = unpackUnorm2x16(overlay.y);
        vec4 layer = sampleRegion(lo,hi,mix(lo,hi,f.st),span);
        rgba.rgb = mix(rgba.rgb,layer.rgb*tint,layer.a);
    }
    return rgba;
}

vec4 blockFace(uint id,int face,vec3 local,float span,vec3 tint) {
    FaceFrame f = faceFrame(id,face,local);
    return faceColor(id,face,f,mix(f.lo,f.hi,f.st),span,tint);
}
#endif
