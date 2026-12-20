// Artist-defined equilibrium radiance and extinction (m^-1) for each
// volcanic aerosol. Local emitters and their bounce enter separately.
const vec4 wastes=vec4(.009,.0010,.0008,.010);
const vec4 soul=vec4(.0006,.0085,.013,.022);
const vec4 crimson=vec4(.020,.0008,.0014,.016);
const vec4 warped=vec4(.0016,.0028,.011,.016);
const vec4 basalt=vec4(.010,.0065,.006,.024);

vec4 ashAt(ivec3 quart) {
    uvec2 brick=worldBrickSummary(quart);
    if (!brickHasClimate(brick))
        return mat4(wastes,soul,crimson,warped)*habitats[0]+basalt*habitats[1].x;
    uint tag=brickClimate(brick);
    if (tag==KV_SOUL_VALLEY) return soul;
    if (tag==KV_CRIMSON) return crimson;
    if (tag==KV_WARPED) return warped;
    if (tag==KV_BASALT) return basalt;
    return wastes;
}

vec4 cinderAir(vec3 p,vec3 world) {
    vec3 q = .25*p-.5;
    ivec3 a = ivec3(floor(q));
    vec3 f = fract(q);
    f = f*f*(3.-2.*f);
    vec4 medium = vec4(0.);
    for (int i=0;i<8;i++) {
        ivec3 delta = (ivec3(i)>>ivec3(0,1,2))&1;
        vec3 w = mix(1.-f,f,vec3(delta));
        medium += w.x*w.y*w.z*ashAt(a+delta);
    }
    medium=mix(wastes,medium,quality.biome_strength);
    vec3 drift = world-vec3(.25,.34,-.5)*secondsNow;
    float ash = cloudNoise(drift/32.,2048,true);
    float dust = cloudNoise((drift+ash*5.)/8.,8192,true);
    medium.w *= .36+.83*ash+.43*dust;
    return medium;
}
