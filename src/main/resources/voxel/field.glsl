// For each world-space sample, cache a collimated light transmittance and
// E/pi for the +/- hemispheres on each axis. Never wrap across the outer edge.
layout(std430,binding=13) buffer LightGrid {
    uint beams[163840];
    uint lamps[163840];
    uvec2 lobes[491520];
    uvec2 draft[491520];
};
const ivec3 gridSize = ivec3(64,40,64);
ivec3 gridBase() { return ivec3(floor(eye))-gridSize/2; }
int gridIndex(ivec3 q) { return q.x + 64*(q.z + 64*q.y); }
int draftIndex(ivec3 cell) {
    ivec3 p = cell+originFrame.xyz;
    return gridIndex(ivec3(p.x&63,int((uint(p.y)^0x80000000u)%40u),p.z&63));
}
ivec3 gridInvocation() {
    return ivec3(gl_GlobalInvocationID.x,gl_GlobalInvocationID.y/64u,gl_GlobalInvocationID.y%64u);
}
bool inGrid(ivec3 q) { return all(lessThan(uvec3(q),uvec3(gridSize))); }
float gridCoverage(ivec3 q) {
    vec3 edge = min(vec3(q),vec3(gridSize-1-q));
    return smoothstep(0.,6.,min(edge.x,min(edge.y,edge.z)));
}
uint packEnergy(vec3 x) { return packUnorm4x8(vec4(sqrt(max(vec3(0.),x))*.5,0.)); }
vec3 energy(uint word) {
    vec3 x = unpackUnorm4x8(word).rgb;
    return x*x*4.;
}
vec3 lampEstimate(ivec3 cell,uvec2 data) {
    ivec3 q = cell-gridBase();
    vec3 distant = localFlux(data)*1.4;
    if (!inGrid(q)) return distant;
    return mix(distant,energy(lamps[gridIndex(q)]),gridCoverage(q));
}
vec3 exteriorSky(vec3 n,float open) {
    return diffuseSky()*(.59+.33*n.y)*open*open;
}
vec3 irradianceAt(ivec3 local,vec3 n,float open) {
    vec3 coarse = exteriorSky(n,open);
    ivec3 q = local-gridBase();
    if (!inGrid(q)) return coarse;
    int id = 3*gridIndex(q);
    vec3 value = vec3(0.);
    for (int axis=0;axis<3;axis++) {
        if (abs(n[axis])<.001) continue;
        uvec2 pair = lobes[id+axis];
        value += n[axis]*n[axis]*energy(n[axis]>0. ? pair.x : pair.y);
    }
    return mix(coarse,value,gridCoverage(q));
}
// E+ - E- equals four times the first moment of the incoming radiance.
// The mean of the six lobes estimates its zeroth moment. Convolve those
// moments with the phase function, excluding the separate directional beam.
vec3 scatteredAt(ivec3 local,vec3 ray,float open,float g) {
    ivec3 q = local-gridBase();
    vec3 background = diffuseSky()*.63*open;
    if (!inGrid(q)) return background;
    int id = 3*gridIndex(q);
    vec3 mean = vec3(0.), first = vec3(0.);
    for (int axis=0;axis<3;axis++) {
        uvec2 pair = lobes[id+axis];
        vec3 a = energy(pair.x), b = energy(pair.y);
        mean += a+b;
        first += (a-b)*ray[axis];
    }
    return mix(background,max(vec3(0.),mean/6.+.75*g*first),gridCoverage(q));
}
