// Actor metadata keeps its own 8-bit skylight and zero low nibble.
// Solid block metadata uses 6 bits of sky, one recoverable axis flag and
// the high material bit. Translucent geometry keeps a full material byte.
int opaqueSurfaceId(int code) {
    // Disambiguate the two opaque sprite tags from water and actors.
    return code==16 ? 32 : code==14 ? 33 : code;
}
int solidSurfaceId(vec4 data) {
    return opaqueSurfaceId(surfaceId(data) | ((int(round(data.w*255.)) & 1)<<4));
}
bool foliageReceiver(int id,uvec2 block) {
    return id==2 || id==10 || (id==0 && (worldKind(block)==4u || worldKind(block)==7u));
}
int transparentSurfaceId(vec4 data) {
    return surfaceId(data)==0 ? 0 : materialByte(data)&31;
}
float solidSky(vec4 data) {
    return solidSurfaceId(data)==0 ? data.w : float(int(round(data.w*255.))>>2)/63.;
}
vec3 geometricNormal(vec4 data, int id, vec3 shadingNormal) {
    if (id==0 || id==16 || (int(round(data.w*255.))&2)==0) return shadingNormal;
    return sign(shadingNormal)*step(vec3(.9),abs(shadingNormal));
}
