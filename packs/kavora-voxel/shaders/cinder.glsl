// Artist-defined equilibrium radiance and extinction (m^-1) for each
// volcanic aerosol. Local emitters and their bounce enter separately.
vec4 ashAt(ivec3 quart) {
    uint tag = brickClimate(worldBrickSummary(quart));
    if (tag==1u) return vec4(.0006,.0085,.013,.022);
    if (tag==2u) return vec4(.020,.0008,.0014,.016);
    if (tag==3u) return vec4(.0016,.0028,.011,.016);
    if (tag==4u) return vec4(.010,.0065,.006,.024);
    return vec4(.009,.0010,.0008,.010);
}

vec4 cinderAir(vec3 p,vec3 world) {
    vec3 q = .25*p-.5;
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
    float dust = cloudNoise((drift+ash*5.)/8.,8192,true);
    medium.w *= .36+.83*ash+.43*dust;
    return medium;
}
