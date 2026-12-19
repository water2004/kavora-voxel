// A thin ice layer, high enough to remain sunlit after the lower deck
// enters the planet shadow. The beam and geometry use the same altitude.
const float ICE_KM = 5.72;
const float ICE_TILT = .012;

#ifdef BAKE_CIRRUS
// Spare skyView border, no additional texture or sampler. Two side samples
// resolve the local sun elevation change across the visible cap at dusk.
void iceBeams(uint i,float sy,float rain) {
    if (i<9u || i>12u) return;
    bool moon = i==12u;
    float mu = moon ? -sy : clamp(sy+(float(i)-10.)*ICE_TILT,-1.,1.);
    vec3 flux = moon ? FLUX_M*smoothstep(.07,.14,-sy) : FLUX_S;
    imageStore(skyViewOut,ivec2(i,0),vec4(flux*beamAt(ICE_KM,mu,rain),1.));
}
#else

#include "cloud_field.glsl"
#include "cloud_response.glsl"

// A thin 2.5D ice veil. Integrate only the intersected part of the slab
// and keep its own distance, even above the layer on a descending ray.
vec4 iceVeil(vec3 d,float reach,out float distance) {
    distance=0.;
    float amount=1.-smoothstep(.24,.94,weather);
    if (amount<=0. || skyScale.x<0.) return vec4(0.);
    const float thickness=420.;
    float y=worldPosition.y-(63.+1000.*ICE_KM-.5*thickness);
    vec2 limits=cloudLimits(y,d.y,cloudCurvature(d.y),thickness,reach);
    float span=limits.y-limits.x;
    if (span<=0.) return vec4(0.);
    float t=limits.x+.5*span;
    float footprint=max(2.,.00142*t/max(.12,abs(d.y)));
    float density=iceDensity(d.xz*t,footprint);
    if (abs(d.y)<.3) {
        density=.50*density+.25*iceDensity(d.xz*(limits.x+.18*span),footprint)
                            +.25*iceDensity(d.xz*(limits.y-.18*span),footprint);
    }
    float tau=.037*density*span*amount*(1.-smoothstep(.74*CLOUD_RANGE,CLOUD_RANGE,t));
    if (tau<.0001) return vec4(0.);
    float c=clamp(dot(d,solar),-1.,1.);
    float tilt=clamp(t*c/(6371000.*ICE_TILT),-1.,1.);
    vec3 sun=mix(airLight(10),airLight(tilt<0.?9:11),abs(tilt));
    bool lunar=solar.y<-.07;
    vec3 upper=airLight(4);
    float vertical=tau*thickness/max(span,1.);
    vec2 column=.5*vec2(vertical);
    float phase=phaseLookup(lunar?-c:c,true,true);
    vec2 response=twoStream(column,column.x/max(.055,cloudLightY()),phase,d.y,true);
    vec3 source=cloudSource(column,true,upper,lunar?airLight(12):sun,response);
    distance=t;
    float alpha=1.-exp(-tau);
    return vec4(airPerspective(source,d,t)*alpha,alpha);
}
#endif
