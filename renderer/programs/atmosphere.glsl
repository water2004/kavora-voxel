#ifndef ATMOSPHERE_GLSL
#define ATMOSPHERE_GLSL
#include "air_model.glsl"
layout(binding=33) uniform sampler2D skyView;

vec3 airLight(int index) {
    return texelFetch(skyView,ivec2(index,0),0).rgb;
}

// The disc can remain partially visible when its centre is below the
// horizon. Only the single shadowed beam fades out during handoff.
vec3 directLight() {
    if (inNether) return vec3(0.);
    if (inEnd) return airLight(7)*quality.sun;
    return airLight(int(shadowState.z))*(shadowState.w*quality.sun/AIR_PI);
}
vec3 flashLight() { return endFlash.w*vec3(.044,.038,.087); }

vec3 airDiffuse() {
    if (inNether) return vec3(0.);
    if (inEnd) return airLight(6)*quality.sky_light+flashLight();
    return airLight(6)*quality.sky_light;
}
// The first spherical moment of L is one quarter of the difference
// of opposite cosine-weighted hemispheres. Reconstruct its linear term.
mat3 endGradient() {
    return .75*mat3(airLight(0)-airLight(1),airLight(2)-airLight(3),airLight(4)-airLight(5));
}

#ifndef SKY_BACKGROUND
vec3 endDome(vec3 n) {
    // Interpolate signed cosine lobes as for the local probe grid.
    vec3 dome = n.x*n.x*airLight(int(n.x<0.))
              + n.y*n.y*airLight(2+int(n.y<0.))
              + n.z*n.z*airLight(4+int(n.z<0.));
    return dome*quality.sky_light+flashLight();
}
#endif

vec3 moonTint() { return airLight(1)/vec3(.157,.244,.322); }

vec3 skyAir(vec3 d, vec3 sun, float rain) {
    float cosAz = dot(d.xz,sun.xz)*inversesqrt(max(1e-14,dot(d.xz,d.xz)*dot(sun.xz,sun.xz)));
    float u = acos(clamp(cosAz,-1.,1.))/AIR_PI;
    float h = airHeight();
    float horizon = tangentMu(h);
    vec2 size = textureSize(skyView,0);
    float x = .5+u*(size.x-1.);
    float y = 17.5+(size.y-18.)*sqrt(max(0.,d.y-horizon)/(1.-horizon));
    vec3 sky = textureLod(skyView,vec2(x,y)/size,0.).rgb;
    if (d.y<horizon) {
        float down = 17.5-16.*sqrt((horizon-d.y)/(1.+horizon));
        vec3 below = textureLod(skyView,vec2(x,down)/size,0.).rgb;
        // The spherical ground supplies the lower boundary radiance.
        // A downward ray crosses the humid lower atmosphere before reaching it.
        float vertical = (.235+.46*rain)*(1.-exp(-h/.145));
        float opacity = 1.-exp(-vertical/max(.023,-d.y));
        vec3 field = mix(sky,airLight(6),.32*smoothstep(.02,.60,-d.y));
        below = mix(below*vec3(.63,.82,.62),field,opacity);
        sky = mix(sky,below,smoothstep(0.,.085,horizon-d.y));
    }
    return sky;
}

// Radiance reference for the sky and the angular footprint integral on
// glossy interfaces. Bound the disc for a finite presentation range.
vec3 solarDisc(vec3 sun,float rain) {
    return quality.sun_glare*(56./AIR_PI)*airLight(0)*(1.-rain);
}

vec3 skyDiscs(vec3 d, vec3 sun, float rain) {
    float c = dot(d,sun);
    if (abs(c)<1.-.0015*max(quality.sun_size*quality.sun_size,1.)) return vec3(0.);
    vec3 tangent = normalize(cross(sun, abs(sun.z)<.98 ? vec3(0,0,1) : vec3(1,0,0)));
    vec2 uv = vec2(dot(tangent,d),dot(cross(sun,tangent),d));
    float mask = 1.-smoothstep(.025,.028,max(abs(uv.x),abs(uv.y))/quality.sun_size);
    float lunar = 1.-smoothstep(.001,.0012,dot(uv,uv));
    vec3 disc = c>0. ? solarDisc(sun,rain)*mask : vec3(.99,.94,.82)*lunar*moonTint()*(1.-rain);
    float limit = tangentMu(airHeight());
    return disc*smoothstep(limit-.004,limit+.004,d.y);
}

// Integral of the triangular ozone density profile from sea level to h.
float ozoneColumn(float h) {
    float q = clamp(h-25.,-15.,15.);
    return 7.5+q*(1.-abs(q)/30.);
}

// Use the local midpoint in the active world. For distant terrain integrate
// exp(-h/H) along a linear height ramp analytically. Curvature lowers that
// ramp by a parabola, with mean sag 2/3 of its midpoint value for flat rays.
// Weight the correction towards the dense endpoint on steep trajectories.
vec3 pathDensity(float h, float mu, float ds) {
    float mid = altitude(h,mu,.5*ds);
    if (ds<=.512) return profiles(mid);
    float end = altitude(h,mu,ds);
    float dh = abs(end-h);
    float sag = .5*(h+end)-mid;
    if (dh<.01) return profiles(max(0.,mid+sag/3.));
    vec2 invH = vec2(.125,1./1.2);
    vec2 x = dh*invH;
    vec2 correction = 4.*sag*inversesqrt(36.+x*x);
    vec2 density = exp(min(vec2(1.),(correction-min(h,end))*invH))*(1.-exp(-x))/x;
    return vec3(min(density,vec2(1.)),abs(ozoneColumn(h)-ozoneColumn(end))/dh);
}

// One segment with a constant incident field at the observer. Does not
// include local mist, in-scattering from blocks or a camera-path fog pass.
vec3 airPerspective(vec3 sceneLinear, vec3 ray, float meters) {
    if (!terrestrial) return sceneLinear;
    float ds = max(0.,meters)*.001;
    vec3 density = pathDensity(airHeight(),ray.y,ds)*quality.aerial;
    vec3 tau = airExtinction(density,weather)*ds;
    vec3 tr = exp(-tau);
    float c = dot(ray,solar);
    vec3 source = airSource(density,airPhase(c,weather),weather)*airLight(0)
                + airSource(density,airPhase(-c,weather),weather)*airLight(1)
                + airScattering(density,weather)*airLight(5);
    return sceneLinear*tr + source*stepWeight(tau,tr,ds);
}
#endif
