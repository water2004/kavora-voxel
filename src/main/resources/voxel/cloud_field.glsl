// SPDX-FileCopyrightText: Copyright (c) 2026 HaringPro
// SPDX-License-Identifier: Apache-2.0
// Adapted from Revelation's Shape.glsl via Kavora's revelation_cloud.slang.
// GLSL sampling, local coordinates and filtering for VoxelRenderer.
layout(binding=90) uniform sampler2DArray cloudMaps;
layout(binding=91) uniform sampler3D cloudAlligator;
layout(binding=92) uniform sampler3D cloudCurl;

float cloudGradient(vec2 uv) {
    const float inset = .5/32.;
    return textureLod(cloudMaps,vec3(clamp(uv,inset,1.-inset),2.),5.).r;
}

// Integrate the positive part and square root of an eroded density
// across a uniform distribution matching the two filtered moments.
float shapedCloud(vec2 moments,float gradient,float cover,float h) {
    float profile = gradient*cover;
    float scale = .75*gradient;
    float mean = profile-.75+scale*moments.x;
    float variance = max(0.,moments.y-moments.x*moments.x);
    float radius = max(.001,scale*sqrt(3.*variance));
    float low = max(.001,mean-radius);
    float high = max(low,mean+radius);
    float fraction = saturate((high-low)/(2.*radius));
    float a = sqrt(low), b = sqrt(high);
    float root = (2./3.)*(low+high+a*b)/(a+b);
    float liquid = mix(.5*(low+high),root,profile);
    return fraction*liquid*mix(.10,1.,smoothstep(.10,.50,h));
}

float cloudMean(float gradient,float coverage,float h) {
    // Last mip stores the first and second moments of the whole tile.
    return shapedCloud(textureLod(cloudAlligator,vec3(.5),7.).rg,gradient,coverage,h);
}

// SPDX-FileCopyrightText: Copyright (c) 2026 HaringPro
// SPDX-License-Identifier: Apache-2.0
// Revelation high field, adapted to the camera-relative wind origins
// and separate mip chains used by VoxelRenderer.
float iceDensity(vec2 local,float footprint) {
    vec2 p = local+icePhaseUV.xy;
    vec4 f = textureLod(cloudMaps,vec3(p/786000.,2.),1.);
    vec3 types = clamp(1.5*f.xyz-.5,0.,1.);
    types.z *= 2.;
    types *= types*types;
    if (f.w<.001 || dot(types,vec3(1.))<1e-6) return 0.;
    vec2 curl = textureLod(cloudMaps,vec3(p/48000.,0.),0.).ba;
    const mat2 turn = mat2(-.73736888,.67549029,-.67549029,-.73736888);
    vec2 uv = turn*(local*.001+curl)*.05+icePhaseUV.zw-.1*f.w;
    float lod = clamp(log2(max(1.,footprint*(2048./20000.))),0.,5.);
    vec3 fine = textureLod(cloudMaps,vec3(2.*uv,1.),lod).xyz;
    vec3 broad = textureLod(cloudMaps,vec3(uv,1.),max(0.,lod-1.)).xyz;
    return saturate(dot(mix(fine*fine,broad,f.xyz),types)*(8.*f.w*f.w));
}
