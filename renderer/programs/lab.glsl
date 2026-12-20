// shaderLABS LabPBR 1.3. The shader keeps the G and A bytes intact up
// to this point so RGB-only pack textures and explicit zero alpha agree.
layout(binding=KV_BIND_LAB_SOLID) uniform sampler2D solidLab;
layout(binding=KV_BIND_LAB_TRANSLUCENT) uniform sampler2D translucentLab;

struct Lab {
    vec3 normal;
    float ao;
    uvec4 spec;
    uint maps;
};

Lab unpainted(vec3 n) { return Lab(n,1.,uvec4(0),0u); }
bool hasSpec(Lab m) { return (m.maps&2u)!=0u; }
// The two low bits identify the maps. The remaining six store occlusion
// of the key light by the height field, independent of material AO.
float reliefVisibility(Lab m) { return 1.-float(m.maps>>2)/63.; }

Lab readLab(ivec2 p, vec3 ns, bool layer) {
    if ((packFlags&16384)==0) return unpainted(ns);
    vec4 packed = layer ? texelFetch(translucentLab,p,0) : texelFetch(solidLab,p,0);
    uvec4 data = uvec4(round(packed*65535.));
    uint mask = data.z>>8;
    if (mask==0u) return unpainted(ns);
    if (!layer && (mask&1u)!=0u)
        ns=decodeNormal(vec2(data.w&255u,data.w>>8)/255.);
    return Lab(ns,float(data.z&255u)/255.,uvec4(data.x&255u,data.x>>8,data.y&255u,data.y>>8),mask);
}

Lab meshLab(uvec4 g, vec3 n) {
    uint mask=(g.y>>22)&255u;
    if (mask==0u) return unpainted(n);
    vec4 data = unpackUnorm4x8(g.z);
    vec3 ns = (mask&1u)!=0u ? normalize(data.rgb*2.-1.) : n;
    return Lab(ns,data.a,uvec4(round(unpackUnorm4x8(g.w)*255.)),mask);
}

// Complex IOR at normal incidence. The albedo tints the reflected
// radiance of a conductor. Unassigned metal codes use the custom F0.
vec3 metalF0(uint code, vec3 tint) {
    const vec3 N[8] = vec3[8](
        vec3(2.9114,2.9497,2.5845), vec3(.18299,.42108,1.3734),
        vec3(1.3456,.96521,.61722), vec3(3.1071,3.1812,2.3230),
        vec3(.27105,.67693,1.3164), vec3(1.91,1.83,1.44),
        vec3(2.3757,2.0847,1.8453), vec3(.15943,.14512,.13547));
    const vec3 K[8] = vec3[8](
        vec3(3.0893,2.9318,2.767), vec3(3.4242,2.3459,1.7704),
        vec3(7.4746,6.3995,5.3031), vec3(3.3314,3.3291,3.135),
        vec3(3.6092,2.6248,2.2921), vec3(3.51,3.4,3.18),
        vec3(4.2655,3.7153,3.1365), vec3(3.9291,3.19,2.3808));
    if (code>237u) return tint;
    vec3 n=N[code-230u], k=K[code-230u];
    return tint*((n-1.)*(n-1.)+k*k)/((n+1.)*(n+1.)+k*k);
}

float labScatter(Lab m) { return quality.subsurface*max(0.,(float(m.spec.b)-65.)/190.); }
float labGlow(Lab m) { return m.spec.a==255u ? 0. : float(m.spec.a)/254.; }
vec3 labEmission(Lab m, vec3 albedo) { return quality.emissive*quality.lab_emission*5.*albedo*labGlow(m); }

DryMaterial labFinish(Lab m, vec3 albedo, DryMaterial fallback) {
    if (!hasSpec(m)) return fallback;
    uint g=m.spec.g;
    bool metal=g>=230u;
    vec3 f0=metal ? metalF0(g,albedo) : vec3(float(g)/255.);
    float pores=m.spec.b<=64u ? float(m.spec.b)/64. : 0.;
    return DryMaterial(f0,saturate(quality.lab_roughness*(1.-float(m.spec.r)/255.)),
                       float(metal),saturate(quality.porosity*pores));
}

bool labDebug() { return debugView>=12 && debugView<=15; }

vec3 labChannels(Lab m) {
    if (m.maps==0u) return vec3(0.);
    if (debugView==12) return (m.maps&1u)!=0u ? .5+.5*m.normal : vec3(0.);
    if (debugView==13) return vec3(m.spec.rgb)/255.;
    if (debugView==14) return vec3(m.ao,labScatter(m),labGlow(m));
    return vec3(float(m.maps&1u),float(hasSpec(m)),float(m.spec.g>=230u));
}
