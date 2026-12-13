// For each world-space sample, cache a collimated light transmittance and
// E/pi for the +/- hemispheres on each axis. Never wrap across the outer edge.
layout(std430,binding=13) buffer LightGrid {
    // Two RGB8 values. Store a signed 5:5:5 first moment in their
    // unused high bytes. Beam transmittance and lamp energy stay distinct.
    uvec2 directCells[163840];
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

// All stages touching the world-indexed draft must agree on the
// update phase, including edits and newly exposed cells on a scroll.
bool refreshProbe(ivec3 cell) {
    ivec3 old = cell-ivec3(floor(eye-deltaFar.xyz))+gridSize/2;
    int phase = (cell.y+((cell.z+originFrame.z)>>4))&3;
    return eyeHistory.w<=0. || !inGrid(old) || phase==(originFrame.w&3);
}

float gridCoverage(ivec3 q) {
    vec3 edge = min(vec3(q),vec3(gridSize-1-q));
    return smoothstep(0.,6.,min(edge.x,min(edge.y,edge.z)));
}
uint packEnergy(vec3 x) { return packUnorm4x8(vec4(sqrt(max(vec3(0.),x))*.5,0.)); }
vec3 energy(uint word) {
    vec3 x = unpackUnorm4x8(word).rgb;
    return x*x*4.;
}
// LocalLight attenuates one Manhattan hop by 212/256, then removes
// three codes from the strongest channel. Invert this recurrence for a
// soft path-length estimate. Closely packed lights overlap, but an
// extended sheet must not scale with its count of interior voxels.
vec3 spreadLamps(uvec2 data) {
    vec3 color = localFlux(data);
    float peak = max(color.r,max(color.g,color.b));
    if (peak<=.0) return vec3(0.);
    const float decay = 212./256.;
    const float offset = (3./255.)/(1.-decay);
    float hops = log((peak+offset)/(1.+offset))/log(decay);
    float d = .79*hops;
    float r2 = d*d;
    float edge = max(0.,1.-r2/196.);
    float falloff = 2.03*edge*edge/(r2+.9);
    return color*(falloff/peak);
}

vec3 lampEstimate(ivec3 cell,uvec2 data) {
    ivec3 q = cell-gridBase();
    vec3 distant = spreadLamps(data);
    if (!inGrid(q)) return distant;
    return mix(distant,energy(directCells[gridIndex(q)].y),gridCoverage(q));
}
uvec2 packDirect(vec3 trans,vec3 local,vec3 first) {
    vec3 m = clamp(first/max(1e-6,luminance(local)),vec3(-1.),vec3(1.));
    uvec3 s = uvec3(ivec3(round(m*15.)))&31u;
    uint code = s.x|(s.y<<5u)|(s.z<<10u);
    return uvec2(packUnorm4x8(vec4(trans,0.))|(code<<24u),
                 packEnergy(local)|((code>>8u)<<24u));
}

vec3 lampMoment(uvec2 probe) {
    int code = int((probe.x>>24u)|((probe.y>>24u)<<8u));
    return vec3(bitfieldExtract(code,0,5),bitfieldExtract(code,5,5),bitfieldExtract(code,10,5))/15.;
}

// The grid stores the mean over 4 pi. Reconstruct the cosine response
// as a blend between isotropic illumination and one dominant direction.
// This preserves unit mean over all normals, including opposed emitters.
vec3 lampIrradiance(ivec3 cell,uvec2 data,vec3 n) {
    ivec3 q = cell-gridBase();
    vec3 distant = spreadLamps(data);
    if (!inGrid(q)) return distant;
    uvec2 entry = directCells[gridIndex(q)];
    vec3 moment = lampMoment(entry);
    float w = length(moment);
    float gain = 1.-min(w,1.)+4.*max(0.,dot(moment,n))/max(1.,w);
    return mix(distant,energy(entry.y)*gain,gridCoverage(q));
}

vec3 exteriorSky(vec3 n,float open) {
    if (inEnd) return diffuseSky();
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
