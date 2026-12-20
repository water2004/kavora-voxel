layout(local_size_x=8, local_size_y=8) in;
layout(binding=KV_BIND_COLOR) uniform sampler2D scene;
layout(binding=KV_BIND_DEPTH) uniform sampler2D depthTex;
layout(std140,binding=KV_BIND_CAMERA) uniform Camera {
#include "api/camera.glsl"
};
#include "api/view.glsl"
layout(std140,binding=KV_BIND_ENVIRONMENT) uniform Environment {
#include "api/environment.glsl"
};
#include "parameters.glsl"
#include "world.glsl"
layout(binding=4) uniform sampler2D history;
layout(binding=5,rgba16f) uniform writeonly image2D nextHistory;
layout(binding=6,r32ui) uniform uimage2D displayImage;
layout(binding=7,rgba16f) uniform writeonly image2D volumeImage;
layout(binding=8) uniform sampler2D volumeTex;
layout(binding=KV_BIND_OPAQUE_DEPTH) uniform sampler2D solidDepth;
// LIGHTING and GLOSS keep a single view's reflection here, separate
// from the radiance used by screen rays.
layout(binding=10,rgba16f) uniform image2D lightImage;
layout(binding=11) uniform sampler2D lightTex;
layout(binding=KV_BIND_OPAQUE_COLOR) uniform sampler2D solidColor;
layout(binding=KV_BIND_ACTOR_MOTION) uniform sampler2D actorMotion;
layout(binding=KV_BIND_SOLID) uniform sampler2D solidMaterial;
layout(binding=KV_BIND_TRANSLUCENT) uniform sampler2D translucentMaterial;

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
layout(binding=KV_BIND_ATLAS) uniform sampler2D blockAtlas;
layout(binding=34,rgba32f) uniform image2D meter;
#include "api/resolved.glsl"

#define packFlags int(framePolicy.x)
#define historyState (temporalReuse==0. ? 0. : worldWasEdited!=0 ? -1. : 1.)
#define hasMovingLights ((packFlags & 32768) != 0)
#define hasMaterials ((packFlags & 1) != 0)
#define rainRadius int(precipitationRadius)
#define splashLevel ((packFlags >> 8)&3)
#define immersed ((packFlags & 1024) != 0)
#define inNether ((packFlags & 2048) != 0)
#define inEnd ((packFlags & 4096) != 0)
#define terrestrial ((packFlags & 6144) == 0)
#define debugView int(framePolicy.y)
#define screen viewSize
#define eye viewEye
#define solar vec3(sunState.xy,0.)
#define SUN_RADIUS sunState.z
#define weather sunState.w
#define secondsNow gameSeconds
#define windCycle int(framePolicy.z)
#define windTime framePolicy.w

vec3 mainLight() { return vec3(shadowState.xy,0.); }

// Vertical angular footprint relative to the default 70 degree view.
// Includes modded camera projections, even when no spyglass is equipped.
float viewMagnification() {
    return max(1.,.70020754/max(.01,length(inverseVP[1].xyz)));
}

// A reserved, exactly representable half-float in the two depth guides.
const float CLOUD_SKY = 64000.;
const float CLOUD_PITCH = 32.;
const float CLOUD_BASE = 96.;
const float CLOUD_EXTENT = 3072.;
const vec4 CLOUD_LEVELS = vec4(0.,160.,384.,1000.);
const vec2 CLOUD_WIND = vec2(9.3969262,3.4202014);

// The same smoothed sky state drives the condensate field, self-shadowing
// and ice clouds. Ground wetness follows a separate drying time.
float cloudCover() { return quality.cover*mix(1.,quality.rain_cloud_cover,weather); }
float cloudDensity() { return quality.cloud_density*mix(1.,quality.rain_cloud_density,weather); }

// The dominant crystal texture travels at (31,-2) in the rotated ice
// basis, i.e. (26,17) in world XZ. Thin superposed layers share a
// single moment so interpolate through the gap between the two decks.
vec2 cloudAdvection(float altitude) {
    return quality.cloud_speed*mix(CLOUD_WIND,vec2(26.,17.),smoothstep(3300.,5100.,altitude));
}
#include "climate.glsl"

vec3 lampScale() {
    return quality.lamps*vec3(quality.lamp_red,quality.lamp_green,quality.lamp_blue);
}

float leafLight(float cosine) {
    return (.23+.63*abs(cosine))*(cosine<0. ? quality.leaf_light : 1.);
}

float saturate(float x) { return clamp(x, 0.0, 1.0); }
float luminance(vec3 c) { return dot(c, vec3(.2126,.7152,.0722)); }
vec2 pixelUv(ivec2 p) { return (vec2(p)+.5) / vec2(screen); }

#define reconstruct kvViewPosition
#define eyeDisplacement kvOpticalOffset
#define viewRay kvViewRay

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
// denotes a match. Actor motion survives subsequent transparent draws.
bool previousActorPosition(ivec2 p, inout vec3 before) {
    uvec4 t = uvec4(round(texelFetch(actorMotion,p,0)*255.));
    if (t.y==0u) return false;
    uvec3 q = uvec3(t.x | ((t.z&48u)<<4u), t.y, t.w | ((t.z&192u)<<2u));
    vec3 s = (vec3(q)-vec3(512.,128.,512.))/vec3(511.,127.,511.);
    before += sign(s)*(exp2(abs(s)*16.)-1.)/16384.;
    return true;
}

int surfaceId(vec4 data) { return materialByte(data)&15; }
float vertexOcclusion(vec4 data) { return float(materialByte(data)>>4)/15.; }

#include "material.glsl"

float noise(vec2 pixel) {
    return fract(52.982 * fract(dot(pixel,vec2(.06711056,.00583715))));
}

#include "overlap.glsl"
float overlapWeight(vec3 pos) {
    return terrestrial ? terrainOverlap(pos) : 0.;
}
