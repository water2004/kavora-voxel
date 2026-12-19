// SPDX-FileCopyrightText: Copyright (c) 2026 HaringPro
// SPDX-License-Identifier: Apache-2.0
// Adapted from Revelation's Shape.glsl via Kavora's revelation_cloud.slang.
// GLSL sampling, local coordinates and filtering for Kavora Voxel.
layout(binding=90) uniform sampler2DArray cloudMaps;
layout(binding=91) uniform sampler3D billowTex;

// Revelation high field, adapted to the camera-relative wind origins
// and separate mip chains used by Kavora Voxel.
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
