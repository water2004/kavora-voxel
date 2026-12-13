// Artist-defined equilibrium radiance and extinction (m^-1) for each
// volcanic aerosol. Local emitters and their bounce enter separately.
vec4 ashAt(ivec3 quart) {
    uvec2 v = voxel(4*quart+2);
    uint tag = (v.x>>17)&127u;
    if (tag==1u) return vec4(.0015,.0125,.019,.027);
    if (tag==2u) return vec4(.039,.0024,.0028,.033);
    if (tag==3u) return vec4(.004,.006,.018,.028);
    if (tag==4u) return vec4(.021,.015,.020,.046);
    return vec4(.028,.005,.003,.023);
}

vec4 cinderAir(vec3 p,vec3 world) {
    vec3 q = clamp(.25*p-.5,vec3(0.),vec3(extent/4-1)-.001);
    ivec3 a = ivec3(q);
    vec3 f = fract(q);
    f = f*f*(3.-2.*f);
    vec4 medium = vec4(0.);
    for (int i=0;i<8;i++) {
        ivec3 delta = (ivec3(i)>>ivec3(0,1,2))&1;
        vec3 w = mix(1.-f,f,vec3(delta));
        medium += w.x*w.y*w.z*ashAt(a+delta);
    }
    vec3 drift = world-vec3(.25,.34,-.5)*secondsNow;
    float ash = cloudNoise(drift/32.,2048,true);
    medium.w *= .64+.72*ash;
    return medium;
}
