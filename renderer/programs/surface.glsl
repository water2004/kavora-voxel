#include "shadow.glsl"
#include "water_sun.glsl"
#ifdef PRIMARY_SURFACE
#include "caustic_sample.glsl"
#endif
#include "emitters.glsl"

// Resolve irradiance on the receiving side of the surface. Cells touching
// the receiver have a finite footprint. Missing solid-angle support at a
// corner contributes local occlusion independently of the normalized light.
vec4 sampleLight(vec3 p, vec3 n, out vec3 bounce, out float ao,bool stationary) {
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
        uvec2 c = worldLoad(base+delta);
        if (worldKind(c)==2u || worldKind(c)==0u) continue;
        light += vec4(lampIrradiance(base+delta,n,stationary),skyAccess(c))*k;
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
    vec3 beamSpec;
};

Lighting incidentLight(uvec2 block, vec3 p, vec3 n, vec4 light, vec3 indirect,
                       float ao, float proximity, bool leaves, float scatter, bool secondaryRay, Highlight h) {
    float open = light.a;
    vec3 air = mainLight();
    vec3 r = p+n*.025;
    float depth = proximity<1. ? observedWaterDepth(r) : 0.;
    bool localWater = proximity>0. && worldKind(atPoint(r))==3u;
    float wet = mix(float(depth>0.),float(localWater),proximity);
    float cosine = leaves ? .23+.63*abs(dot(n,air)) : max(0.,dot(n,air));
    float transmission = scatter*max(0.,-dot(h.normal,air));
    vec3 direct = vec3(0.);
    vec3 specular = vec3(0.);
    if (!inNether && cosine>0. && wet<1. && open>0.) {
        vec3 face=n;
#ifdef RAY_SHADOWS
        // Sodium emits both sides of crossed vegetation. Start the ray
        // on its illuminated side even when viewing the back of a quad.
        if (leaves && dot(n,air)<0.) face=-n;
#endif
        vec3 trans=surfaceShadow(p+face*(secondaryRay ? .034 : .015),face,air,proximity,secondaryRay);
        trans = mix(vec3(1.),trans,materialScale.x);
        if (air.y>.04 && open>.01) trans *= cloudLight(worldPosition.xyz+(p-eye),air,secondsNow,weather);
        vec3 flux = directLight()*trans*smoothstep(.0,.64,open)*(1.-wet);
        float shading = max(0.,dot(h.normal,air));
        if (!leaves && h.alpha2>0.) cosine = min(shading,cosine*2.);
        direct = flux*cosine;
        float radius2 = inEnd ? .096 : SUN_RADIUS*SUN_RADIUS;
        if (h.alpha2>0.) specular = flux*shading*ggx(h,air,radius2);
    }
    if (!inNether && transmission>0. && wet<1.) {
        // Single forward lobe for thin leaves and translucent solids.
        // Query on the illuminated side so the receiver cannot self-shadow.
        vec3 exitPoint = p-n*(leaves ? .04 : 1.025);
        vec3 tr=surfaceShadow(exitPoint,-n,air,proximity,secondaryRay);
        tr = mix(vec3(1.),tr,materialScale.x);
        if (air.y>.04) tr*=cloudLight(worldPosition.xyz+p-eye,air,secondsNow,weather);
        float forward = pow(saturate(dot(air,-h.view)),4.);
        direct += directLight()*tr*transmission*(.36+.52*forward)*(1.-wet);
    }
    vec3 sky = exteriorSky(n,open)*skyReturn(viewerClimate());
    if (wet>0. && !inNether) {
        vec3 bent = refractedSun(air);
        float path = depth/bent.y;
        vec3 tr = vec3(0.);
        if (depth>0.) {
            vec3 entry = r+bent*path;
            vec3 at = entry+.012*air;
            vec3 vis = secondaryRay ? terrainBeam(at,air) : terrainShadow(at,vec3(0.,1.,0.),air);
            if (air.y>.04) vis *= cloudLight(worldPosition.xyz+entry-eye,air,secondsNow,weather);
            tr = vis*waterBeamThrough(air,bent,path);
            sky = exteriorSky(n,1.)*exp(-WATER_EXTINCTION*(1.24*depth));
        }
        if (localWater) {
            float traced;
            vec3 detail = waterSunlight(r,air,bent,!secondaryRay,traced);
            float confidence = depth>0. ? proximity : 1.;
            if (traced>0. && depth>0.) confidence = min(confidence,coverage(r+bent*traced));
            tr = mix(tr,detail,confidence);
            if (traced>0.) path = mix(path,traced,confidence);
        }
#ifdef PRIMARY_SURFACE
        float footprint = length(p-eye)*2.*length(inverseVP[1].xyz)/float(screen.y);
        tr *= mix(1.,causticGain(r,air,bent,path),1.-smoothstep(.08,.35,footprint));
#endif
        cosine = leaves ? .23+.63*abs(dot(n,bent)) : max(0.,dot(n,bent));
        direct += directLight()*tr*(wet*cosine);
    }
    ao = mix(1.,ao,materialScale.y);
    vec3 ambient = mix(sky,indirect*lightingScale.w,proximity)*ao;
    vec3 local = light.rgb;
    if (inNether) {
        // The fine quadrature already accounts for panels and individual
        // lava hits. Only fill its outer fringe and the coarser region.
        float coarse = 1.-gridCoverage(ivec3(floor(p))-gridBase());
        if (coarse>.0) {
            vec3 heat = thermalIrradiance(p,n);
            ambient += lightingScale.z*coarse*ao*max(vec3(0.),heat-local);
        }
    }
    vec3 irradiance = ambient+local*lightingScale.z+direct;
    if (worldKind(block)==3u && leaves) irradiance *= vec3(.58,.84,.91);
    return Lighting(irradiance+vec3(inEnd ? .00038 : .0035),ambient,specular);
}

vec3 emitted(uvec2 block,vec3 albedo,float proximity) {
    float strength = worldEmission(block);
    float bright = max(albedo.r,max(albedo.g,albedo.b));
    float core = smoothstep(.07,.49,bright);
    float mask = worldKind(block)==2u ? .28+.72*core : .023+.977*core;
    return worldTint(block)*strength*strength*proximity*mask*(.65+3.4*albedo);
}
