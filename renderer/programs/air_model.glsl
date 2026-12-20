// Spherical atmosphere. Distances and density scale heights in km, coefficients in km^-1.
// RGB basis after Hillaire 2020, with a denser aerosol layer for Kavora's low sun.
#ifndef AIR_MODEL_GLSL
#define AIR_MODEL_GLSL
layout(binding=29) uniform sampler2D airTransmission;
layout(binding=31) uniform sampler2D airMultiple;
const float AIR_PI = 3.14159265359;
const float PLANET = 6371.0;
const float TOP = 100.0;
#define MOLECULE (vec3(.005802, .013558, .033100)*quality.rayleigh)
#define OZONE (vec3(.000650, .001881, .000085)*quality.ozone)
#define AEROSOL (.017*quality.aerosol)
const float WET_EXTRA = .045;
const float ALBEDO = .18;

float airHeight() {
    return clamp((worldPosition.y - 63.) * .001, .001, TOP-.01);
}

float tangentMu(float h) {
    return -sqrt(h*(2.*PLANET+h))/(PLANET+h);
}

// Use factored differences of squares for sea-level observers and short segments.
float altitude(float h, float mu, float s) {
    float r = PLANET+h;
    float dr2 = s*(s+2.*r*mu);
    return max(0., h + dr2/(sqrt(max(0.,r*r+dr2))+r));
}

float topDistance(float h, float mu) {
    float b = (PLANET+h)*mu;
    float q = (TOP-h)*(2.*PLANET+TOP+h);
    float z = sqrt(b*b+q);
    return b < 0. ? z-b : q/max(.000001,z+b);
}

float groundDistance(float h, float mu) {
    float b = -(PLANET+h)*mu;
    float q = h*(2.*PLANET+h);
    return q/max(.000001,b+sqrt(max(0.,b*b-q)));
}

vec3 profiles(float h) {
    return vec3(exp(vec2(-.125,-1./1.2)*h), max(0., 1.-abs(h-25.)/15.));
}

vec3 airExtinction(vec3 density, float rain) {
    return density.x*MOLECULE + density.y*(AEROSOL + WET_EXTRA*rain) + density.z*OZONE;
}

vec3 airScattering(vec3 density, float rain) {
    return density.x*MOLECULE + density.y*(.9*(AEROSOL + WET_EXTRA*rain));
}

// Integral of a constant source across one segment, including the small optical depth limit.
vec3 stepWeight(vec3 depth, vec3 through, float ds) {
    return ds*mix(1.-.5*depth,(1.-through)/max(vec3(1e-6),depth),greaterThan(depth,vec3(.002)));
}

// Endpoints are texel centres. Horizon rays get the highest angular resolution.
// As in Bruneton's distance mapping, a lookup never crosses the planet shadow.
vec3 clearPath(float h, float mu, float rain) {
    float last = sqrt(h*(2.*PLANET+h)) + sqrt(TOP*(2.*PLANET+TOP));
    float u = (topDistance(h,mu)-(TOP-h))/(last-(TOP-h));
    vec2 size = textureSize(airTransmission,0);
    vec2 uv = (clamp(vec2(u,sqrt(h/TOP)),0.,1.)*(size-1.)+.5)/size;
    vec4 t = textureLod(airTransmission,uv,0.);
    return t.rgb*exp(-WET_EXTRA*rain*t.a);
}

// A finite light behind the planet contributes in proportion to the visible cap.
// Use the centre of the exposed chord interval as the effective elevation.
vec3 pathToLight(float h, float mu, float rain, float radius) {
    float edge = tangentMu(h);
    float gap = mu-edge;
    if (gap <= -radius) return vec3(0.);
    float center = mu + .5*max(0.,radius-gap);
    return smoothstep(-radius,radius,gap)*clearPath(h,center,rain);
}

vec3 multipleSource(float h, float mu, float rain) {
    // Two adjacent 32x32 endpoints. Keep the horizon at node 12 exactly.
    float u = (sign(mu)*sqrt(abs(mu))*19.+12.)/31.;
    vec2 size = textureSize(airMultiple,0);
    vec2 uv = (clamp(vec2(u,sqrt(h/TOP)),0.,1.)*(size*vec2(.5,1.)-1.)+.5)/size;
    if (rain <= 0.) return textureLod(airMultiple,uv,0.).rgb;
    if (rain >= 1.) return textureLod(airMultiple,uv+vec2(.5,0.),0.).rgb;
    return mix(textureLod(airMultiple,uv,0.).rgb,textureLod(airMultiple,uv+vec2(.5,0.),0.).rgb,rain);
}

// Phase functions normalized over 4 pi. Both direction vectors point away from the eye.
vec2 airPhase(float c, float rain) {
    float g = mix(.89,.78,rain);
    float inv = inversesqrt(max(.001,1.+g*g-2.*g*c));
    float rayleigh = (3./(16.*AIR_PI))*(1.+c*c);
    float mie = rayleigh*(2.*(1.-g*g)/(2.+g*g))*inv*inv*inv;
    // During rain a diffuse incident field replaces the unresolved fraction
    // of the direct beam. Both kernels retain unit angular integral.
    return mix(vec2(rayleigh,mie),vec2(.25/AIR_PI),.93*rain);
}

vec3 airSource(vec3 density, vec2 phase, float rain) {
    return density.x*MOLECULE*phase.x + density.y*(.9*(AEROSOL+WET_EXTRA*rain))*phase.y;
}
#endif
