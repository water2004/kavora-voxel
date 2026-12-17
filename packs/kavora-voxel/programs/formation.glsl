#include "cloud_field.glsl"
layout(binding=69) uniform sampler3D cloudBodyTex;  // near-ground mist
layout(binding=71) uniform sampler2D cloudWeatherTex;
layout(binding=94) uniform sampler3D cloudProfileTex;

const float CLOUD_EXTINCTION = .06;
const float CLOUD_BIAS = 470.;
const float CLOUD_STEP = .024;
const float CLOUD_RANGE = 24000.;

// XZ stays camera-relative, Y is height above the condensation level.
// CPU origins retain the phase of the weather maps outside the terrain wrap.
vec3 cloudOrigin() {
    return vec3(0.,worldPosition.y-CLOUD_BASE,0.);
}

float cloudCurvature(float mu) {
    return max(1e-9,(1.-mu*mu)/(2.*6371000.));
}

// Solve y(t) = y(0)+mu*t+curvature*t^2 for a bounded spherical deck.
// Handle observers in, below or above the layer, including a tangent flight.
vec2 cloudLimits(float y, float mu, float curvature, float thickness, float reach) {
    vec2 delta = vec2(-y,thickness-y);
    vec2 q = vec2(mu*mu)+4.*curvature*delta;
    if (q.y<0. || (y>thickness && mu>=0.)) return vec2(0.);
    vec2 roots = sqrt(max(vec2(0.),q));
    float t0 = 0., t1 = 0.;
    if (mu>=0.) {
        vec2 t = 2.*delta/max(vec2(1e-7),mu+roots);
        t0 = max(0.,t.x);
        t1 = t.y;
    } else {
        t0 = max(0.,-2.*delta.y/(-mu+roots.y));
        t1 = (-mu+roots.y)/(2.*curvature);
        if (q.x>=0.) {
            // At grazing incidence two intervals may intersect the shell.
            // Keep both and let the density test discard the empty gap.
            float again = (-mu+roots.x)/(2.*curvature);
            if (y<0.) t0 = again;
            else if (again>=reach) t1 = min(t1,2.*y/(-mu+roots.x));
        }
    }
    return clamp(vec2(t0,t1),0.,reach);
}

vec2 cloudThreshold(float rain) {
    return mix(vec2(.45,.75),vec2(.10,.30),rain*rain)+.32*(1.-skyScale.x);
}

// RenderPearl sets the W address mode to repeat. Keep both endpoint
// coverages on texel centres so clear sky never samples an overcast column.
vec3 cloudProfile(vec3 state) {
    float pad = .5/float(textureSize(cloudProfileTex,0).z);
    state.z = clamp(state.z,pad,1.-pad);
    return textureLod(cloudProfileTex,state,0.).rgb;
}

// A 64 km map gives local thickness and profile type. The 512 km
// modulation controls broad clearings without stretching the shape noise.
vec4 cloudState(vec3 p,vec2 threshold,float footprint) {
    vec2 xz = p.xz+cloudPhase.xz;
    float lod = clamp(log2(max(1.,footprint/62.5)),0.,5.);
    vec2 field = textureLod(cloudMaps,vec3(xz/64000.,0.),lod).rg;
    float h = p.y/(CLOUD_EXTENT*max(field.x,.001));
    float coverage = saturate((field.x-threshold.x)/(threshold.y-threshold.x));
    if (coverage<.10 || h>=1.-.5/32.) return vec4(0.);
    float region = textureLod(cloudMaps,vec3(xz/512000.+.75,2.),2.).b;
    coverage *= saturate((region-threshold.x)/(.8*threshold.y-threshold.x));
    return vec4(field.y,h,coverage,field.x);
}

float cloudDensity(vec3 p,vec2 threshold,float footprint,out vec2 column) {
    column = vec2(0.);
    if (p.y<=0. || p.y>=CLOUD_EXTENT) return 0.;
    vec4 state = cloudState(p,threshold,footprint);
    if (state.z<.05) return 0.;
    float gradient = cloudGradient(state.xy);
    float erosion = footprint>15.625 ? 1.125 : .75;
    if (gradient*state.z<max(.05,.75-erosion*gradient)) return 0.;

    vec3 local = p;
    local.xz += mod(cloudPhase.xz+10000.,20000.)-10000.;
    local.y += CLOUD_BASE+1256.-cloudPhase.y;
    local -= vec3(.93969262,.5,.34202014)*(.30*CLOUD_EXTENT*state.y);
    local.y += dot(local.xz,vec2(.2,.3));
    vec3 uv = local/2000.;
    float lod = clamp(log2(max(1.,footprint/15.625)),0.,7.);
    vec3 curl = textureLod(cloudCurl,uv*2.,lod).rgb;
    uv += curl*(gradient*(1.-state.z)*.30);
    vec2 moments = textureLod(cloudAlligator,uv,lod).rg;
    float rho = shapedCloud(moments,gradient,state.z,state.y);
    column = cloudProfile(state.xyz).rg*(CLOUD_EXTINCTION*CLOUD_EXTENT*state.w);
    return rho;
}

float cloudDensity(vec3 p, vec2 threshold, float footprint) {
    vec2 unused;
    return cloudDensity(p,threshold,footprint,unused);
}

// Fixed radial shells serve the visible deck and its projected transmittance.
float firstCloudShell(float nearT) {
    float first = floor(log2((nearT+CLOUD_BIAS)/CLOUD_BIAS)/CLOUD_STEP);
    return CLOUD_BIAS*exp2(first*CLOUD_STEP);
}

// On distant cells integrate two densities before shading. Move the light
// query to their centre of mass. A continuous split avoids concentric seams.
float cloudCell(inout vec3 p, vec3 d, float ds, vec2 threshold, out float footprint, out vec2 column) {
    float split = smoothstep(47.,106.,ds);
    footprint = .65*ds*(1.-.5*split);
    vec3 offset = d*(.25*ds*split);
    float a = cloudDensity(p-offset,threshold,footprint,column);
    if (split<=0.) return a;
    vec2 other;
    float b = cloudDensity(p+offset,threshold,footprint,other);
    float inv = 1./max(a+b,1e-6);
    p += offset*((b-a)*inv);
    column = (column*a+other*b)*inv;
    return .5*(a+b);
}

float cloudCell(inout vec3 p, vec3 d, float ds, vec2 threshold, out float footprint) {
    vec2 unused;
    return cloudCell(p,d,ds,threshold,footprint,unused);
}

// Orthographic projection onto the light plane centred on the observer.
// Camera-relative coordinates preserve the 65536 m weather wrap.
mat2x3 cloudPlane(vec3 light) {
    vec3 z = abs(light.z)<.98 ? vec3(0,0,1) : vec3(1,0,0);
    vec3 u = normalize(cross(light,z));
    return mat2x3(u,cross(light,u));
}
