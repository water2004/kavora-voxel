#include "caustic.glsl"
#include "waves.glsl"
layout(binding=50) uniform sampler3D focusTex;

float causticGain(vec3 p,vec3 light,vec3 bent,float path) {
    if (path<=0.) return 1.;
    float depth = path*bent.y;
    vec2 at = worldPosition.xz + ((p-eye)+path*bent).xz;
    float wind = waveStrength(at);
    // The swell changes the entry point over a longer period. Apply its
    // displacement to the short band without tiling it four times as fast.
    vec2 tilt = textureLod(swellTex,at/64.,0.).zw*wind*quality.swell;
    vec2 origin = at-depth*deflection(tilt,light,bent);
    float plane = depth*wind*quality.chop/(FOCUS_DEPTH*FOCUS_WIND);
    vec3 uv = vec3(origin/16.,clamp(plane-.5,.5,7.5)/8.);
    float gain = textureLod(focusTex,uv,0.).x;
    float visible = smoothstep(.075,.44,light.y)*(1.-.58*weather);
    visible *= 1.-smoothstep(28.,49.,depth);
    return max(0.,mix(1.,gain,quality.caustics*visible*min(1.,plane)));
}
