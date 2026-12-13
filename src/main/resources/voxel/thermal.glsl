// Emitted radiance of an extended lava surface, in working RGB.
const vec3 MOLTEN = vec3(1.92,.42,.048);
layout(binding=79) uniform sampler3D thermalTex;

vec3 thermalOrigin() {
    return vec3(-96.,-float(originFrame.y),-96.);
}

// Directional first moment and spherical mean, with the common emission
// spectrum factored out. The conventional Nether occupies y = 0..127.
vec4 thermalField(vec3 p) {
    vec3 uv = (p-thermalOrigin())/vec3(320.,128.,320.);
    vec3 f = min(uv,1.-uv);
    float fade = smoothstep(0.,.125,min(f.x,f.z))*smoothstep(0.,.046875,f.y);
    if (fade<=0.) return vec4(0.);
    return textureLod(thermalTex,uv,0.)*fade;
}

vec3 thermalIrradiance(vec3 p,vec3 n) {
    vec4 field = thermalField(p+2.*n);
    return MOLTEN*max(0.,field.w+2.*dot(n,field.xyz));
}

vec3 thermalScatter(vec3 p,vec3 ray,float g) {
    vec4 field = thermalField(p);
    return MOLTEN*max(0.,field.w+3.*g*dot(ray,field.xyz));
}
