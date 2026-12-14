#include "shadow.glsl"
#include "water_sun.glsl"
#ifdef PRIMARY_SURFACE
#include "caustic_sample.glsl"
#endif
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
        light += vec4(lampIrradiance(base+delta,c,n),skyAccess(c))*k;
        sum += k;
        bounce += irradianceAt(base+delta,n,skyAccess(c))*k;
    }
    ao = .35+.65*sqrt(min(1.,sum));
    bounce /= max(.001,sum);
    return light/max(.001,sum);
}

// For an opaque camera surface, separate view-independent illumination
// from the specular response to this particular eye. The same visibility
// queries apply to diffuse and glossy light from each finite emitter.
struct Lighting {
    vec3 total;
    vec3 ambient;
    vec3 localSpec;
    vec3 beamSpec;
};

Lighting incidentLight(uvec2 block, vec3 p, vec3 n, vec4 light, vec3 indirect,
                       float ao, float proximity, bool leaves, bool secondaryRay, Highlight h) {
    float open = light.a;
    vec3 air = mainLight();
    vec3 r = p+n*.025;
    bool submerged = proximity>0. && kind(atPoint(r))==3u;
    vec3 lightDir = submerged ? refractedSun(air) : air;
    float cosine = max(0.,dot(n,lightDir));
    if (leaves) cosine = .23+.63*abs(dot(n,lightDir));
    vec3 direct = vec3(0.);
    vec3 specular = vec3(0.);
    if (!inNether && cosine>0. && submerged) {
        float path;
        vec3 tr = waterSunlight(r,air,lightDir,!secondaryRay,path);
#ifdef PRIMARY_SURFACE
        tr *= causticGain(r,air,lightDir,path);
#endif
        direct = directLight()*tr*cosine;
    } else if (!inNether && cosine>0. && open>0.) {
        vec3 trans = proximity<1. ? vec3(ridgeLight(p+n*.028,lightDir,0.)) : vec3(1.);
        if (proximity>0.) {
            vec3 visible = secondaryRay ? columnVisibility(p+n*.034,lightDir)
                : filteredShadow(p+n*.015,n,lightDir);
            trans = mix(trans,visible,proximity);
        }
        if (lightDir.y>.04 && open>.01) trans *= cloudLight(positionTime.xyz+(p-eye),lightDir,secondsNow,weather);
        vec3 flux = directLight()*trans*smoothstep(.0,.64,open);
        float shading = max(0.,dot(h.normal,lightDir));
        if (!leaves && h.alpha2>0.) cosine = min(shading,cosine*2.);
        direct = flux*cosine;
        // The End's light is distributed over a wide apparent disk.
        float radius2 = inEnd ? .096 : SUN_RADIUS*SUN_RADIUS;
        if (h.alpha2>0.) specular = flux*shading*ggx(h,lightDir,radius2);
    }
    vec3 ambient = mix(exteriorSky(n,open),indirect,proximity)*ao;
    vec3 localSpec = vec3(0.);
    vec3 local = secondaryRay ? light.rgb : localRadiance(p,n,light.rgb,proximity,true,h,localSpec);
    if (inNether) {
        // The fine quadrature already accounts for panels and individual
        // lava hits. Only fill its outer fringe and the coarser region.
        float coarse = 1.-gridCoverage(ivec3(floor(p))-gridBase());
        if (coarse>.0) {
            vec3 heat = thermalIrradiance(p,n);
            ambient += coarse*ao*max(vec3(0.),heat-local);
        }
    }
    vec3 irradiance = ambient+local+direct;
    if (kind(block)==3u && leaves) irradiance *= vec3(.58,.84,.91);
    return Lighting(irradiance+vec3(inEnd ? .00038 : .0035),ambient,localSpec,specular);
}

vec3 emitted(uvec2 block,vec3 albedo,float proximity) {
    float strength = emission(block);
    float bright = max(albedo.r,max(albedo.g,albedo.b));
    float core = smoothstep(.07,.49,bright);
    float mask = kind(block)==2u ? .28+.72*core : .023+.977*core;
    return pigment(block)*strength*strength*proximity*mask*(.65+3.4*albedo);
}
