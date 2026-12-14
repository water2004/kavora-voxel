// SPDX-FileCopyrightText: Copyright (c) 2026 HaringPro
// SPDX-FileCopyrightText: Copyright (c) 2026 Kavora contributors
// SPDX-License-Identifier: Apache-2.0
// Revelation OPAC mapping, adapted to a packed buffer and a 3D beam atlas.
layout(std430,binding=95) readonly buffer CloudNetwork {
    vec4 weights[14834];
    uint logPhase[1536];
};
const float KNOT_RANGE = exp2(6.5)-1.;
const vec3 DEPTH_RANGE = vec3(3.21887582,3.21887582,4.8598124); // log(1 + [24,24,128])
float cloudAsymmetry(bool ice) { return ice ? .771331454 : .852483196; }
float phaseTexel(int i) { return unpackHalf2x16(logPhase[i/2])[i&1]; }

float phaseLookup(float cosine,bool ice,bool disc) {
    float a = acos(clamp(cosine,-1.,1.))*.63661977237-1.;
    float u = .5+.5*a/mix(1.98,1.,abs(a));
    float x = 511.*saturate(u/mix(.84,1.,u));
    int i = min(510,int(x));
    int offset = 512*((ice ? 2 : 0)+(disc ? 3 : 0));
    float p = exp2(mix(phaseTexel(offset+i),phaseTexel(offset+i+1),x-float(i)));
    return disc ? p : p*(ice ? 1.000370 : 1.000441);
}
float cloudLightY() { return solar.y<-.07 ? -solar.y : solar.y; }
float beamIndex() { return 24.*cloudLightY(); }

// Anchor the sky lighting grids to advected material, not to the eye.
float skySpacing(int cascade) { return cascade==0 ? 500. : 3000.; }
vec2 skyGridOffset(int cascade) {
    vec2 origin = cascade==2 ? icePhaseUV.xy : cloudPhase.xz;
    return fract(origin/skySpacing(cascade));
}
