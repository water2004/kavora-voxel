#ifndef VOXEL_ATLAS
#define VOXEL_ATLAS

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

vec4 atlasRegion(uvec2 packed,vec2 f,float span) {
    vec2 lo = unpackUnorm2x16(packed.x);
    vec2 hi = unpackUnorm2x16(packed.y);
    float lod = atlasMip(hi-lo,span);
    vec2 margin = min((hi-lo)*.5,vec2(.51*exp2(ceil(lod)))/textureSize(blockAtlas,0));
    return textureLod(blockAtlas,clamp(mix(lo,hi,f),lo+margin,hi-margin),lod);
}

// The model and atlas are shared. A live column can use its observed
// biome tint even for a chunk that is no longer in the game client.
vec4 blockFace(uint id,int face,vec3 local,float span,vec3 tint) {
    uvec4 pair = palette[id].uv[face>>1];
    uvec2 packed = (face&1)==0 ? pair.xy : pair.zw;
    vec2 f = face<2 ? local.xz : face<4 ? local.xy : local.zy;
    uint flags = palette[id].info.z >> (4+face*3);
    if ((flags&1u)!=0u) f=f.yx;
    if ((flags&2u)!=0u) f.x = 1.-f.x;
    if ((flags&4u)!=0u) f.y = 1.-f.y;
    vec4 rgba = atlasRegion(packed,f,span);
    if (((palette[id].info.y>>(24+face))&1u)!=0u) rgba.rgb *= tint;
    if (face>=2 && (palette[id].info.z&(1u<<27u))!=0u) {
        vec4 overlay = atlasRegion(palette[id].boxes[0].xy,f,span);
        rgba.rgb = mix(rgba.rgb,overlay.rgb*tint,overlay.a);
    }
    return rgba;
}
#endif
