#include "shadow.glsl"
#include "emitters.glsl"

// Resolve irradiance on the receiving side of the surface. Cells touching
// the receiver have a finite footprint. Missing solid-angle support at a
// corner contributes local occlusion independently of the normalized light.
vec4 sampleLight(vec3 p, vec3 n, out vec3 bounce, out float ao) {
    bounce = vec3(0.);
    vec3 f = fract(p-.5);
    ivec3 base = ivec3(floor(p-.5));
    vec4 light = vec4(0.);
    float sum = 0.;
    for (int i=0;i<8;i++) {
        ivec3 delta = (ivec3(i)>>ivec3(0,1,2))&1;
        vec3 w = mix(1.-f,f,vec3(delta));
        float k = w.x*w.y*w.z;
        if (k<.0005) continue;
        uvec2 c = voxel(base+delta);
        if (kind(c)==2u || kind(c)==0u) continue;
        light += vec4(lampEstimate(base+delta,c),skyAccess(c))*k;
        sum += k;
        bounce += irradianceAt(base+delta,n,skyAccess(c))*k;
    }
    ao = .35+.65*sqrt(min(1.,sum));
    bounce /= max(.001,sum);
    return light/max(.001,sum);
}

vec3 diffuseRadiance(vec3 albedo, uvec2 block, vec3 p, vec3 n, vec4 light, vec3 indirect,
                     float ao, float proximity, bool leaves, bool secondaryRay) {
    float open = light.a;
    vec3 lightDir = solar.y<0. ? -solar : solar;
    float cosine = max(0.,dot(n,lightDir));
    if (leaves) cosine = .23+.63*abs(dot(n,lightDir));
    vec3 direct = vec3(0.);
    if (cosine>.0 && open>.0) {
        vec3 trans = proximity<1. ? vec3(ridgeLight(p+n*.028,lightDir,0.)) : vec3(1.);
        if (proximity>.0) {
            vec3 transmittance = secondaryRay ? columnVisibility(p+n*.034,lightDir)
                : filteredShadow(p+n*.015,n,lightDir);
            trans = mix(trans,transmittance,proximity);
        }
        vec3 flux = solar.y<0. ? moonColor() : sunColor(solar,weather);
        direct = flux*cosine*trans*smoothstep(.0,.64,open);
        if (lightDir.y>.04 && open>.01) direct *= cloudLight(positionTime.xyz+(p-eye),lightDir,secondsNow,weather);
    }
    vec3 ambient = mix(exteriorSky(n,open),indirect,proximity);
    vec3 local = localRadiance(p,n,light.rgb,proximity,!secondaryRay);
    vec3 irradiance = ambient*ao+local+direct;
    if (kind(block)==3u && leaves) irradiance *= vec3(.21,.37,.46);
    vec3 glow = pigment(block)*emission(block);
    return albedo*(irradiance+vec3(.0035)) + glow*proximity*(.22+3.*albedo);
}
