#ifndef WATER_MEDIUM_GLSL
#define WATER_MEDIUM_GLSL

const float WATER_ETA = 1./1.333;
float waterFresnel(float mu) {
    float eta = WATER_ETA;
    float muT = sqrt(1.-eta*eta*(1.-mu*mu));
    vec2 f = (vec2(eta*mu,mu)-vec2(muT,eta*muT))/(vec2(eta*mu,mu)+vec2(muT,eta*muT));
    return .5*dot(f,f);
}

vec3 refractedSun(vec3 light) {
    float y = sqrt(1.-WATER_ETA*WATER_ETA*(1.-light.y*light.y));
    return vec3(light.x*WATER_ETA,y,light.z*WATER_ETA);
}

// Power crossing a horizontal interface is E_air cos(theta_air).
// The refracted beam carries this power through a different solid angle.
float waterBeam(vec3 light,vec3 below) {
    return max(0.,light.y)*(1.-waterFresnel(light.y))/below.y;
}

// Flat-interface limit of the bent beam, also used for distant beds.
vec3 waterBeamThrough(vec3 air,vec3 bent,float path,vec3 sigma) {
    return exp(-sigma*path)*waterBeam(air,bent);
}

// A single interface can resolve several receivers with different optical
// lengths. They share the incident field and the same refracted direction.
struct WaterMedium {
    vec3 sigma;
    float ratio;
    float particles;
    vec3 light;
};

WaterMedium waterMedium(vec3 dir,vec3 dome,vec3 local,vec3 sun,vec3 air,vec4 climate) {
    vec3 bent = refractedSun(air);
    float cosine = clamp(dot(bent,dir),-1.,1.);
    float phase = .84*pow(1.16-.8*cosine,-1.5);
    float ratio = 1.+max(-dir.y,0.)*1.24;
    vec3 light = .23*dome+.33*lightingScale.z*local+waterScale.w*sun*(.25*phase*waterBeam(air,bent));
    return WaterMedium(waterAttenuation(climate),ratio,waterParticles(climate),light);
}

vec3 waterPath(vec3 bottom,float reach,WaterMedium m) {
    vec3 integral = (1.-exp(-m.sigma*reach*m.ratio))/(m.ratio*m.sigma);
    return bottom*exp(-m.sigma*reach) + m.particles*integral*m.light;
}

vec3 waterPath(vec3 bottom,vec3 dir,float reach,vec3 dome,vec3 local,vec3 sun,vec3 air,vec4 climate) {
    return waterPath(bottom,reach,waterMedium(dir,dome,local,sun,air,climate));
}
#endif
