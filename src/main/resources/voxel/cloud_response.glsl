// SPDX-FileCopyrightText: Copyright (c) 2026 Kavora contributors
// SPDX-License-Identifier: MIT
// Adapted for two cached elevations and two wind-relative low sky grids.
#include "cloud_model.glsl"
#include "cloud_quadrature.glsl"
layout(binding=97) uniform sampler3D cloudBeamAtlas;
layout(binding=99) uniform sampler3D cloudSkyAtlas;

struct CloudAngle {
    float band;
    float t;
    float elevation;
    float phase;
    float view;
};
CloudAngle cloudAngle(float cosine,float view,bool ice) {
    float mu = cloudLightY();
    float polar = log2(1.+KNOT_RANGE*sqrt(max(0.,.5*(1.-cosine))))*(5./6.5);
    float i = min(floor(polar),4.);
    float r = sqrt(max(1e-12,(1.-cosine*cosine)*(1.-mu*mu)));
    return CloudAngle(i,polar-i,saturate(.5+.5*(view-mu*cosine)/r),phaseLookup(cosine,ice,true),view);
}

float beamResponseAt(vec3 depths,CloudAngle angle,bool ice) {
    vec3 state = clamp(log(1.+depths)/DEPTH_RANGE,0.,1.);
    float row = ice ? 12.+3.*state.z : 11.*state.z;
    vec3 uv = (vec3(23.*state.x,16.*angle.band+row,15.*state.y)+.5)/vec3(24.,96.,32.);
    const vec3 nextKnot = vec3(0.,1./6.,0.), nextSun = vec3(0.,0.,.5);
    float a = fract(beamIndex());
    vec4 k = mix(textureLod(cloudBeamAtlas,uv,0.),textureLod(cloudBeamAtlas,uv+nextSun,0.),a);
    uv += nextKnot;
    vec4 m = mix(textureLod(cloudBeamAtlas,uv,0.),textureLod(cloudBeamAtlas,uv+nextSun,0.),a);
    float t = angle.t, s = 1.-t;
    vec2 value = mix(k.xy,m.xy,t*t*(3.-2.*t))+t*s*(s*k.zw-t*m.zw);
    return max(0.,mix(value.x,value.y,angle.elevation));
}

vec4 skyPrediction(vec2 xz,float h,bool ice) {
    float row = ice ? 24.+3.*h : h*11.;
    int cascade = ice ? 2 : 1;
    vec2 farUV = .5+(xz/skySpacing(cascade)+skyGridOffset(cascade))/16.;
    vec4 farSky = textureLod(cloudSkyAtlas,vec3(farUV,(row+(ice ? .5 : 12.5))/28.),0.);
    if (ice) return farSky;
    vec2 delta = (xz/skySpacing(0)+skyGridOffset(0))/16.;
    float edge = smoothstep(.32,.47,max(abs(delta.x),abs(delta.y)));
    return mix(textureLod(cloudSkyAtlas,vec3(.5+delta,(row+.5)/28.),0.),farSky,edge);
}

// The sky network predicts only higher-order light from above. Compute
// single scattering against the actual local depths, then partition the
// remaining probability between the two boundaries without adding energy.
float skyFraction(vec2 depth,int knot,float prediction,bool ice) {
    int i = (ice ? 4 : 0)+knot, j = (ice ? 4 : 0)+3-knot;
    vec2 single = vec2(dot(SKY_WEIGHT[i],exp(-depth.x*SKY_MASS[i])),
                       dot(SKY_WEIGHT[j],exp(-depth.y*SKY_MASS[j])))/dot(SKY_WEIGHT[i]+SKY_WEIGHT[j],vec4(1.));
    return single.x+min(prediction,max(0.,1.-single.x-single.y));
}

vec3 cloudSource(vec2 xz,float h,vec2 column,float tau,float inward,CloudAngle angle,
                 bool ice,vec3 upper,vec3 beam) {
    vec4 value = skyPrediction(xz,saturate(h),ice);
    float t = 1.5*(angle.view+1.);
    int i = clamp(int(t),0,2);
    float sky = mix(skyFraction(column,i,value[i],ice),skyFraction(column,i+1,value[i+1],ice),t-float(i));
    // Repeated Lambertian ground returns use conservative two-stream
    // transfer. The network already contains in-cloud multiple scattering.
    const float m = .57735027;
    const vec3 A = vec3(.198,.179,.134);
    float mu = max(0.,cloudLightY());
    float g = cloudAsymmetry(ice);
    float total = column.x+column.y;
    float depth = (1.-g)*total;
    float E = exp(-depth*(1.+g)/max(.0001,mu));
    float flux = mu*(m*(1.+E)+mu*(1.-E))/AIR_PI;
    vec3 ground = A*(2.*m*upper+flux*beam)/(2.*m+depth*(1.-A));
    float solarSource = angle.phase*exp(-tau)+beamResponseAt(vec3(tau,inward,total),angle,ice);
    return mix(ground,upper,sky)+beam*(solarSource/(1.+.065*solarSource));
}
