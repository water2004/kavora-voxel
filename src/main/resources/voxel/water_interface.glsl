#include "waves.glsl"
#include "ripple.glsl"

// Project the pixel onto the horizontal wave field. Filter more strongly
// along the long direction, retaining cross-wave detail at grazing angles.
vec4 filteredBand(sampler2D field,vec2 coord,vec2 axis,vec2 footprint,float period,float peak,out float retained) {
    vec2 uv = coord/period;
    vec4 center = textureLod(field,uv,0.);
    float filterWidth = footprint.x/peak;
    retained = exp(-1.3*filterWidth*filterWidth-4.*pow(footprint.y/peak,2.));
    if (footprint.x*128.>period && retained>.002) {
        vec2 offset = axis*(.31*min(footprint.x,peak*.71)/period);
        vec4 sides = textureLod(field,uv+offset,0.) + textureLod(field,uv-offset,0.);
        center += (sides-2.*center)*(.28*smoothstep(1.,3.,footprint.x*128./period));
    }
    return center*retained;
}

vec3 waveNormal(vec3 pos,vec3 ray,float dist,float open,vec3 geometry,out float sigma) {
    vec2 x = positionTime.xz+pos.xz;
    float minor = length(inverseVP[1].xyz)*2.*dist/float(screen.y);
    vec2 footprint = vec2(minor/max(.012,abs(dot(geometry,ray))),minor);
    vec2 axis = normalize(ray.xz+vec2(.000001));
    float longBand, shortBand;
    vec4 a = filteredBand(swellTex,x,axis,footprint,64.,9.,longBand);
    vec4 b = filteredBand(chopTex,x,axis,footprint,16.,2.2,shortBand);
    float wind = waveStrength(x)*mix(.22,1.,open);
    vec4 wave = (a+b)*wind;
    vec2 slope = wave.zw;
    if (geometry.y>.92) slope += rainPatch(eye+pos,footprint.x,false)[2].xz;
    vec3 n = normalize(geometry-vec3(slope.x,0.,slope.y));
    sigma = .004+wind*.031*sqrt(max(0.,2.-longBand*longBand-shortBand*shortBand));
    return n;
}

const float WATER_ETA = 1./1.333;

float waterFresnel(float mu) {
    float eta = WATER_ETA;
    float muT = sqrt(1.-eta*eta*(1.-mu*mu));
    vec2 f = (vec2(eta*mu,mu)-vec2(muT,eta*muT))/(vec2(eta*mu,mu)+vec2(muT,eta*muT));
    return .5*dot(f,f);
}
