// For each world-space sample, cache a collimated light transmittance and
// E/pi for the +/- hemispheres on each axis. Never wrap across the outer edge.
layout(std430,binding=13) buffer LightGrid {
    // Two RGB8 values. Store a signed 5:5:5 first moment in their
    // unused high bytes. Beam transmittance and lamp energy stay distinct.
    uvec2 directCells[163840];
    // RGB8 on both sides of X/Y/Z. FILTER lends the unused alpha
    // bytes of X+, X- and Y+ to the current frame's local shadow masks.
    uvec2 lobes[491520];
    uvec2 draft[491520];
};
const ivec3 gridSize = ivec3(64,40,64);
ivec3 gridBase() { return ivec3(floor(eye))-gridSize/2; }
int gridIndex(ivec3 q) { return q.x + 64*(q.z + 64*q.y); }
int draftIndex(ivec3 cell) {
    ivec3 p = cell+viewOrigin.xyz;
    return gridIndex(ivec3(p.x&63,int((uint(p.y)^0x80000000u)%40u),p.z&63));
}
ivec3 gridInvocation() {
    return ivec3(gl_GlobalInvocationID.x,gl_GlobalInvocationID.y/64u,gl_GlobalInvocationID.y%64u);
}
bool inGrid(ivec3 q) { return all(lessThan(uvec3(q),uvec3(gridSize))); }

// All stages touching the world-indexed draft must agree on the
// update phase, including edits and newly exposed cells on a scroll.
#include "mobile.glsl"
bool refreshProbe(ivec3 cell) {
    ivec3 old = cell-ivec3(floor(eye-viewDelta))+gridSize/2;
    int mask = int(quality.gi_interval)-1;
    int phase = (cell.y+((cell.z+viewOrigin.z)>>4))&mask;
    return historyState<=0. || !inGrid(old) || phase==(frameNumber&mask)
        || movingChange(vec3(cell)+.5)>.5;
}

// One bit per detailed emitter in each of filter.comp's three visibility bytes.
// This only bounds per-pixel work. The incident field sees the full source set.
const int DETAIL_LIMIT = 8;
const int TILE_WORDS = DETAIL_LIMIT+2;
layout(std430,binding=114) buffer LampCache {
    uvec2 incidentCells[1048576];
    uvec4 lampTags[2048];
    uint lights[2048*TILE_WORDS];
    uvec2 bounceProbes[131072];
};

// Cache slots, emitter references and version tags are all world anchored.
// The same toroidal slot can contain a different logical cell after a scroll.
// Also visit wrapped neighbors for versioning only. When the window moves,
// the old boundary loses a neighbor while the opposite side acquires one.
uint neighborhoodRevision(ivec3 base) {
    uint last = 0u;
    for (int i=0;i<27;i++) {
        ivec3 d = ivec3(i%3,i/9,(i/3)%3)-1;
        last = max(last,worldSectionRevision((base+16*d)&(extent-1)));
    }
    return last;
}
int lampIndex(ivec3 p) {
    ivec3 t = worldSlot(p);
    return t.x+128*(t.z+128*t.y);
}
uvec2 lampAt(ivec3 p) {
    if (any(greaterThanEqual(uvec3(p),uvec3(extent)))) return uvec2(0);
    return incidentCells[lampIndex(p)];
}
int receiverTile(ivec3 p) {
    ivec3 t = worldSlot(p)>>3;
    return t.x+16*(t.z+16*t.y);
}
int lightTile(vec3 p) {
    return TILE_WORDS*receiverTile(clamp(ivec3(floor(p)),ivec3(0),extent-1));
}
ivec3 emitterCell(int tile, int i) {
    uint encoded = lights[tile+2+i];
    ivec3 slotPos = ivec3((uvec3(encoded)>>uvec3(0,14,7))&uvec3(127,63,127));
    return (slotPos-viewOrigin.xyz)&(extent-1);
}
float emitterRadius(uint type) { return type==2u ? .46 : type==7u ? .083 : .16; }

float probeCoverage(vec3 delta) {
    return (1.-smoothstep(23.,31.,length(delta.xz)))*(1.-smoothstep(12.,19.,abs(delta.y)));
}
float gridCoverage(ivec3 q) {
    return probeCoverage(vec3(q-gridSize/2)+.5-fract(eye));
}
uint packEnergy(vec3 x) { return packUnorm4x8(vec4(sqrt(max(vec3(0.),x))*.5,0.)); }
vec3 energy(uint word) {
    vec3 x = unpackUnorm4x8(word).rgb;
    return x*x*4.;
}
vec3 lampEstimate(ivec3 cell) {
    uvec2 entry = lampAt(cell);
    ivec3 q = cell-gridBase();
    if (!hasMovingLights || !inGrid(q)) return energy(entry.y);
    return mix(energy(entry.y),energy(directCells[gridIndex(q)].y),gridCoverage(q));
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
vec3 cosineResponse(uvec2 entry,vec3 n) {
    if ((entry.y&0xffffffu)==0u) return vec3(0.);
    vec3 moment = lampMoment(entry);
    float gain = 1.-min(length(moment),1.)+4.*max(0.,dot(moment,n))/max(1.,length(moment));
    return energy(entry.y)*gain;
}
vec3 lampIrradiance(ivec3 cell,vec3 n,vec3 local) {
    ivec3 q = cell-gridBase();
    if (!hasMovingLights || !inGrid(q)) return local;
    return mix(local,cosineResponse(directCells[gridIndex(q)],n),gridCoverage(q));
}

vec3 lampIrradiance(ivec3 cell,vec3 n) {
    return lampIrradiance(cell,n,cosineResponse(lampAt(cell),n));
}

// 2 m stationary diffuse probes overlap the moving 1 m six-lobe cache.
// Low eight bits in x identify connected receiver samples on each face.
ivec3 cornerOffset(int i) { return ivec3(i&1,(i>>2)&1,(i>>1)&1); }
bool openCorner(uint mask,ivec3 d) {
    return (mask&(1u<<(d.x+2*d.z+4*d.y)))!=0u;
}
int bounceIndex(ivec3 cell) {
    ivec3 q = worldSlot(cell)>>1;
    return q.x+64*(q.z+64*q.y);
}
vec3 diffuseResponse(uvec2 entry,vec3 kernel) {
    return energy(entry.y)*max(0.,1.+dot(lampMoment(entry),kernel));
}
// Face stencil rather than diagonal taps through corners. Each adjacent
// octant must also be open at the exact position where the stencil crosses.
vec3 outerIrradiance(ivec3 cell,vec3 kernel) {
    if (!worldContains(cell)) return vec3(0.);
    ivec3 sub = cell&1;
    uvec2 center = bounceProbes[bounceIndex(cell)];
    if (!openCorner(center.x,sub)) return vec3(0.);
    float weight = 3.;
    vec3 sum = weight*diffuseResponse(center,kernel);
    for (int axis=0;axis<3;axis++) {
        ivec3 other = cell;
        other[axis] += 2*sub[axis]-1;
        if (!worldContains(other)) continue;
        uvec2 adjacent = bounceProbes[bounceIndex(other)];
        if (!openCorner(adjacent.x,other&1)) continue;
        weight += 1.;
        sum += diffuseResponse(adjacent,kernel);
    }
    return sum/weight;
}

vec3 exteriorSky(vec3 n,float open) {
    if (inEnd) return endDome(n);
    return diffuseSky()*(.59+.33*n.y)*open*open;
}
vec3 irradianceAt(ivec3 local,vec3 n,float open) {
    vec3 coarse = exteriorSky(n,open)*skyReturn(viewerClimate());
    ivec3 q = local-gridBase();
    float fine = inGrid(q) ? gridCoverage(q) : 0.;
    if (fine<1.) coarse += lampScale()*outerIrradiance(local,2.*n);
    if (fine<=0.) return coarse;
    int id = 3*gridIndex(q);
    vec3 value = vec3(0.);
    for (int axis=0;axis<3;axis++) {
        if (abs(n[axis])<.001) continue;
        uvec2 pair = lobes[id+axis];
        value += n[axis]*n[axis]*energy(n[axis]>0. ? pair.x : pair.y);
    }
    return mix(coarse,value,fine);
}
// E+ - E- equals four times the first moment of the incoming radiance.
// The mean of the six lobes estimates its zeroth moment. Convolve those
// moments with the phase function, excluding the separate directional beam.
vec3 probeScatter(int index,vec3 ray,float g) {
    int id = 3*index;
    vec3 mean = vec3(0.), first = vec3(0.);
    for (int axis=0;axis<3;axis++) {
        uvec2 pair = lobes[id+axis];
        vec3 a = energy(pair.x), b = energy(pair.y);
        mean += a+b;
        first += (a-b)*ray[axis];
    }
    return max(vec3(0.),mean/6.+.75*g*first);
}
