#ifndef WATER_MEDIUM_GLSL
#define WATER_MEDIUM_GLSL

const float WATER_ETA = 1./1.333;
const float WATER_SCATTERING = .0119;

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

#endif
