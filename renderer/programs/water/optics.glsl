// RESOLVE overwrites every output pixel after water. Reuse the two
// display-sized planes for the air and water ray addresses in the meantime.
layout(binding=113,r32ui) uniform uimage2D airCrossings;
layout(binding=140,r32ui) uniform uimage2D bedCrossings;

float waterSky(vec3 q) {
    uvec2 above = atPoint(q+vec3(0,.4,0));
    float support = worldKind(above)==0u ? 0. : coverage(q);
    return mix(1.,skyAccess(above),support);
}

vec3 interfaceNormal(vec3 pos,vec3 ray,float dist,float open,inout vec3 geometry,Lab lab,
                     out bool inside,out float sigma) {
    // Use the interface normal pointing into air for waves, offsets
    // and DDA startup, even when the camera sees the reverse face.
    inside = immersed && geometry.y<-.92;
    if (inside) geometry = -geometry;
    vec3 n = waveNormal(pos,ray,dist,open,geometry,sigma);
    if (inside) n = -n;
    vec3 face=inside ? -geometry : geometry;
    if ((lab.maps&1u)!=0u) n=visibleNormal(face,normalize(n+lab.normal-face),-ray);
    return n;
}

vec3 airDirection(vec3 ray,vec3 n,bool inside) {
    return inside ? refract(ray,n,1./WATER_ETA) : reflect(ray,n);
}

vec3 aboveSurface(vec3 d,vec3 geometry) {
    if (geometry.y>.92) d.y = max(.002,d.y);
    return normalize(d);
}

vec3 belowSurface(vec3 ray,vec3 n,bool inside,vec3 geometry) {
    vec3 d = inside ? reflect(ray,n) : refract(ray,n,WATER_ETA);
    if (geometry.y>.92) d.y = min(-.002,d.y);
    return normalize(d);
}
