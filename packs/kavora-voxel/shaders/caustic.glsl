#include "water_medium.glsl"

// Periodic flux on eight horizontal receiving planes. Factor out a flat
// interface's translation, so depth filtering follows the refracted ray.
const float FOCUS_DEPTH = 4.;
const float FOCUS_WIND = .56;
const float FOCUS_SCALE = 4096.;
vec2 deflection(vec2 slope,vec3 light,vec3 bent) {
    vec3 n = normalize(vec3(-slope.x,1.,-slope.y));
    vec3 d = refract(-light,n,WATER_ETA);
    return d.xz/max(.25,-d.y)+bent.xz/bent.y;
}
