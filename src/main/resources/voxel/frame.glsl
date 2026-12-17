layout(local_size_x=8, local_size_y=8) in;
layout(binding=0) uniform sampler2D scene;
layout(binding=1) uniform sampler2D depthTex;
// OpticalPalette, one 96-byte record per baked block state.
struct Optical { uvec4 info; uvec4 uv[3]; uvec4 boxes[2]; };
layout(std430,binding=2) readonly buffer World {
    uvec2 cells[1048576];
    Optical palette[32768];
    int bricks[16384]; // flat water layers (0 = air), bit 3 = cutouts, -1 = mixed
    uint lights[2048*26]; // 8³ tiles, two header words and 24 emitter positions
    uint precipitation[8192];
    uint patches[256*17]; // exposed lava faces per receiving section
    uint quarters[1048576]; // 4 m emitter and medium summaries in a 32 x 16 x 32 section ring
};
layout(std140,binding=3) uniform Camera {
    mat4 inverseVP;
    mat4 vp;
    mat4 previousVP;
    vec4 eyeHistory; // w: 0 cut, 1 continuous, -1 local edits (refresh GI)
    ivec4 originFrame;
    vec4 solarRain; // sun.xy, disc half-width, rain
    vec4 keyBeam; // shadow direction, skyView light index, strength
    vec4 deltaFar;
    vec4 positionTime;
    ivec4 sizeFlags;
    vec4 timing; // wall-clock dt, view continuity, simulation dt, actor shadow phase
    vec4 jitterPixels; // current xy, previous zw
    uvec4 weatherMask[11]; // two pairs of rain/snow column rows per vector
    vec4 endFlash; // End flash direction/strength, or Overworld wetness and inverse sky rotation (sin, cos)
    vec4 cloudPhase;  // wind-relative position in the low weather map
    vec4 icePhaseUV;  // high weather origin and rotated cirrus lookup
    uvec4 editedPages[2];
    // Settings.write, changed together at the start of a frame.
    vec4 lightingScale; // sun, diffuse sky, lamps, indirect
    vec4 materialScale; // shadows, occlusion, emission, glass absorption
    vec4 skyScale;      // coverage (negative disables clouds), cloud shadow, galaxy, stars
    vec4 mistScale;     // density, shafts, wetness, ripples
    vec4 waterScale;    // waves, extinction, caustics, submerged shafts
    vec4 imageScale;    // EV, metering, bloom, vignette
    vec4 gradeScale;    // saturation, contrast, warmth, TAA
};
layout(binding=4) uniform sampler2D history;
layout(binding=5,rgba16f) uniform writeonly image2D nextHistory;
layout(binding=6,r32ui) uniform uimage2D displayImage;
layout(binding=7,rgba16f) uniform writeonly image2D volumeImage;
layout(binding=8) uniform sampler2D volumeTex;
layout(binding=9) uniform sampler2D solidDepth;
// VOLUME borrows the upper-left quarter for sky coverage and depth
// moments. After HORIZON, LIGHTING and GLOSS keep a single view's
// reflection here, separate from the radiance used by screen rays.
layout(binding=10,rgba16f) uniform image2D lightImage;
layout(binding=11) uniform sampler2D lightTex;
layout(binding=12) uniform sampler2D solidColor;
layout(binding=14) uniform sampler2D solidMaterial;
layout(binding=15) uniform sampler2D translucentMaterial;

layout(binding=16,rgba16f) uniform image2D opaqueLightImage;
layout(binding=17) uniform sampler2D opaqueLightTex;
layout(binding=18,r32f) uniform image2D hierarchyImage;
layout(binding=19) uniform sampler2D hierarchyTex;

layout(binding=20,rgba16f) uniform writeonly image2D environmentImage;
layout(binding=21) uniform sampler2D environmentTex;

layout(binding=22,rgba16f) uniform image2D windScratch;
layout(binding=23,rgba16f) uniform writeonly image2D swellImage;
layout(binding=24) uniform sampler2D swellTex;
layout(binding=25,rgba16f) uniform writeonly image2D chopImage;
layout(binding=26) uniform sampler2D chopTex;
layout(binding=27) uniform sampler2D blockAtlas;
layout(binding=34,rgba32f) uniform image2D meter;
layout(binding=35) uniform sampler2D resolvedTex;

#define externalResolve ((sizeFlags.z & 65536) != 0)
vec2 resolvedUv(vec2 uv) { return externalResolve ? vec2(uv.x,1.-uv.y) : uv; }
#define hasMovingLights ((sizeFlags.z & 32768) != 0)
#define hasMaterials ((sizeFlags.z & 1) != 0)
#define weatherRadius ((sizeFlags.z >> 4)&15)
#define splashLevel ((sizeFlags.z >> 8)&3)
#define immersed ((sizeFlags.z & 1024) != 0)
#define inNether ((sizeFlags.z & 2048) != 0)
#define inEnd ((sizeFlags.z & 4096) != 0)
#define terrestrial ((sizeFlags.z & 6144) == 0)
#define debugView sizeFlags.w
#define screen sizeFlags.xy
#define eye eyeHistory.xyz
#define solar vec3(solarRain.xy,0.)
#define SUN_RADIUS solarRain.z
#define weather solarRain.w
#define secondsNow positionTime.w
// Row 20 occupies XY. ZW hold the cycle counter and phase within 256 s.
#define windCycle int(weatherMask[10].z)
#define windTime uintBitsToFloat(weatherMask[10].w)

vec3 mainLight() { return vec3(keyBeam.xy,0.); }

// Vertical angular footprint relative to the default 70 degree view.
// Includes modded camera projections, even when no spyglass is equipped.
float viewMagnification() {
    return max(1.,.70020754/max(.01,length(inverseVP[1].xyz)));
}

const float CLOUD_PITCH = 8.;
const float CLOUD_BASE = 1244.;
const float CLOUD_EXTENT = 2000.;
const vec4 CLOUD_LEVELS = CLOUD_EXTENT*vec4(0.,.09375,.25,.5625);
const vec2 CLOUD_WIND = vec2(9.3969262,3.4202014);
// Effective RGB extinction per metre in clear water, shared by all paths.
#define WATER_EXTINCTION (vec3(.153,.071,.047)*waterScale.y)

float saturate(float x) { return clamp(x, 0.0, 1.0); }
float luminance(vec3 c) { return dot(c, vec3(.2126,.7152,.0722)); }
vec2 pixelUv(ivec2 p) { return (vec2(p)+.5) / vec2(screen); }

vec3 reconstruct(vec2 uv, float z) {
    vec4 p = inverseVP * vec4(uv*2.0-1.0, z, 1.0);
    return p.xyz / max(p.w, .00001);
}

// View bobbing adds a view-space translation to the projection, so points
// recovered through inverseVP are measured from the displaced eye. inverseVP[2]
// images P^-1's third column, (0,0,0,k), isolating that offset scaled by k.
vec3 eyeDisplacement() { return inverseVP[2].xyz/inverseVP[2].w; }
vec3 viewRay(vec2 uv) { return normalize(reconstruct(uv,1.)-eyeDisplacement()); }

vec3 decodeNormal(vec2 e) {
    e = e*2.-1.;
    vec3 n = vec3(e,1.-abs(e.x)-abs(e.y));
    n.xy -= sign(n.xy)*clamp(-n.z,0.,1.);
    // Recover axis-aligned block faces exactly at 8-bit octahedral precision.
    n = mix(n,vec3(0.),lessThan(abs(n),vec3(.009)));
    return normalize(n);
}

int materialByte(vec4 data) { return int(round(data.z*255.)); }
// Inverse of the 10/8/10-bit companded actor displacement. Nonzero green
// denotes a match, and a zero material nibble excludes translucent terrain.
bool previousActorPosition(ivec2 p, inout vec3 before) {
    uvec4 t = uvec4(round(texelFetch(translucentMaterial,p,0)*255.));
    if (t.y==0u || (t.z & 15u)!=0u) return false;
    uvec3 q = uvec3(t.x | ((t.z&48u)<<4u), t.y, t.w | ((t.z&192u)<<2u));
    vec3 s = (vec3(q)-vec3(512.,128.,512.))/vec3(511.,127.,511.);
    before += sign(s)*(exp2(abs(s)*16.)-1.)/16384.;
    return true;
}

int surfaceId(vec4 data) { return materialByte(data)&15; }
float vertexOcclusion(vec4 data) { return float(materialByte(data)>>4)/15.; }

#include "material.glsl"

// Match the client height map's first open cell. Signed 14-bit height,
// then two climate bits. Do not wrap into a different column at clip edges.
ivec2 rainColumn(ivec2 cell) {
    if (any(greaterThanEqual(uvec2(cell),uvec2(128)))) return ivec2(0);
    ivec2 p = (cell+originFrame.xz)&127;
    int page = (p.x>>4)+8*(p.y>>4);
    int i = (page<<8)+(p.x&15)+((p.y&15)<<4);
    uint word = precipitation[i>>1] >> uint((i&1)*16);
    return ivec2(bitfieldExtract(int(word),0,14)-originFrame.y,(word>>14u)&3u);
}

float noise(vec2 pixel) {
    return fract(52.982 * fract(dot(pixel,vec2(.06711056,.00583715))));
}

// Match Sodium's horizontal and vertical visibility limits. Only the
// final strip can sample the registered light from the other renderer.
float overlapWeight(vec3 pos) {
    if (!terrestrial) return 0.;
    float range = max(abs(pos.y),length(pos.xz));
    return smoothstep(0.865,1.020,range/max(48.,deltaFar.w));
}
