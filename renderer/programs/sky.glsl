#include "atmosphere.glsl"

#include "noise.glsl"
#include "formation.glsl"
layout(binding=73) uniform sampler2D cloudShadowTex;

// The cache is generated for the current frame's time and dominant light.
float cloudLight(vec3 worldPos,vec3 light,float seconds,float rain) {
    if (quality.clouds==0. || quality.cloud_shadow==0.) return 1.;
    if (!terrestrial) return 1.;
    if (worldPos.y>=CLOUD_BASE+CLOUD_EXTENT || light.y<=.04) return 1.;
    vec3 local = worldPos-worldPosition.xyz;
    vec2 uv = (local*cloudPlane(light))/(CLOUD_PITCH*vec2(textureSize(cloudShadowTex,0)));
    float weight = 1.-smoothstep(.38,.50,length(uv));
    vec4 t = textureLod(cloudShadowTex,.5+uv,0.);
    float y = max(0.,worldPos.y-CLOUD_BASE);
    vec4 levels = CLOUD_LEVELS;
    vec4 w = clamp((y-levels)/(vec4(levels.yzw,CLOUD_EXTENT)-levels),0.,1.);
    float visibility = mix(t.r,t.g,w.x);
    visibility = mix(visibility,t.b,w.y);
    visibility = mix(visibility,t.a,w.z);
    visibility = mix(visibility,1.,w.w);
    float strength = .90*smoothstep(.04,.085,light.y)*(1.-.36*rain);
    return mix(1.,visibility,strength*weight*quality.cloud_shadow);
}

#include "haze.glsl"
#include "environment_ray.glsl"

vec4 environment(vec3 d) {
    if (inNether) return vec4(0.);
    vec2 res = textureSize(environmentTex,0);
    // Inverse of the horizon-weighted elevation map, with a longitude texel
    // of wraparound at both sides. The solar disc is integrated separately.
    float u = atan(d.z,d.x+1e-7) * .159154943 + .5;
    if (inEnd) {
        float v = asin(clamp(d.y,-1.,1.))*.318309886+.5;
        return textureLod(environmentTex,vec2((1.+u*(res.x-2.))/res.x,v),0.);
    }
    float h = asin(clamp(d.y,0.,1.))*.63661977;
    float v = (sqrt(.16+2.4*h)-.4)/1.2;
    return textureLod(environmentTex,vec2((1.+u*(res.x-2.))/res.x,v),0.);
}

// Convolve a finite square sun with the band of unresolved normal slopes.
// The difference of two CDFs widens the glint without increasing its integral.
vec3 reflectedSky(vec3 dir, float sigma) {
    vec4 env = environment(dir);
    if (!terrestrial) return env.rgb;
    if (dot(dir,solar)<.93) return env.rgb+env.a*skyDiscs(dir,solar,weather);
    vec3 t = vec3(solar.y,-solar.x,0.);
    vec2 u = abs(vec2(dot(dir,t),dir.z));
    // At grazing angles a tilt perpendicular to the plane of incidence
    // has less effect on the reflected direction.
    vec2 w = 2.5*sigma*vec2(1.,max(.53,abs(solar.y)));
    vec2 prob = smoothstep(-w,w,u+SUN_RADIUS)-smoothstep(-w,w,u-SUN_RADIUS);
    vec3 glint = solarDisc(solar,weather)*prob.x*prob.y;
    return env.rgb + glint*env.a;
}
