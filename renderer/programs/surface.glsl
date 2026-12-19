#include "shadow.glsl"
#include "water_sun.glsl"
#include "caustic_sample.glsl"
#include "emitters.glsl"
#include "rain_film.glsl"

// Resolve irradiance on the receiving side of the surface. Cells touching
// the receiver have a finite footprint. Missing solid-angle support at a
// corner contributes local occlusion independently of the normalized light.
vec4 sampleLight(vec3 p, vec3 n, out vec3 bounce, out float ao, out vec3 stationary) {
    stationary = vec3(0.);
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
        vec3 fixedLight = cosineResponse(lampAt(base+delta),n);
        stationary += fixedLight*k;
        light += vec4(lampIrradiance(base+delta,n,fixedLight),skyAccess(c))*k;
        sum += k;
        bounce += irradianceAt(base+delta,n,skyAccess(c))*k;
    }
    ao = .35+.65*sqrt(min(1.,sum));
    stationary /= max(.001,sum);
    bounce /= max(.001,sum);
    return light/max(.001,sum);
}

// For an opaque camera surface, separate view-independent illumination
// from the specular response to this particular eye. The same visibility
// queries apply to diffuse and glossy light from each finite emitter.
struct Lighting {
    vec3 ambientAndSun;
    vec3 ambient;
    vec3 beamSpec;
};

Lighting incidentLight(vec3 p, vec3 n, vec4 light, vec3 indirect,
                       float ao, float proximity, bool leaves, Lab lab, bool secondaryRay, Highlight h) {
    float open = light.a;
    vec3 air = mainLight();
    vec3 r = p+n*.025;
    float depth = proximity<1. ? observedWaterDepth(r) : 0.;
    bool localWater = proximity>0. && worldKind(atPoint(r))==3u;
    float wet = mix(float(depth>0.),float(localWater),proximity);
    float cosine = leaves ? .23+.63*abs(dot(n,air)) : max(0.,dot(n,air));
    float transmission = labScatter(lab)*max(0.,-dot(h.normal,air));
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
        trans = mix(vec3(1.),trans*reliefVisibility(lab),materialScale.x);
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
        vec3 sigma = waterAttenuation(localClimate(r));
        float path = depth/bent.y;
        vec3 tr = vec3(0.);
        if (depth>0.) {
            vec3 entry = r+bent*path;
            vec3 at = entry+.012*air;
            vec3 vis = secondaryRay ? terrainBeam(at,air) : terrainShadow(at,vec3(0.,1.,0.),air);
            if (air.y>.04) vis *= cloudLight(worldPosition.xyz+entry-eye,air,secondsNow,weather);
            tr = vis*waterBeamThrough(air,bent,path,sigma);
            sky = exteriorSky(n,1.)*exp(-sigma*(1.24*depth));
        }
        if (localWater) {
            float traced;
            vec3 detail = waterSunlight(r,air,bent,sigma,traced);
            float confidence = depth>0. ? proximity : 1.;
            if (traced>0. && depth>0.) confidence = min(confidence,coverage(r+bent*traced));
            tr = mix(tr,detail,confidence);
            if (traced>0.) path = mix(path,traced,confidence);
        }
        float footprint = pixelSpan(length(p-eye));
        tr *= mix(1.,causticGain(r,air,bent,path),1.-smoothstep(.08,.35,footprint));
        cosine = leaves ? .23+.63*abs(dot(n,bent)) : max(0.,dot(n,bent));
        direct += directLight()*tr*(wet*cosine);
    }
    ao = mix(1.,ao,materialScale.y);
    vec3 ambient = mix(sky,indirect*lightingScale.w,proximity)*ao;
    if (inNether) {
        // The fine quadrature already accounts for panels and individual
        // lava hits. Only fill its outer fringe and the coarser region.
        float coarse = 1.-gridCoverage(ivec3(floor(p))-gridBase());
        if (coarse>.0) {
            vec3 heat = thermalIrradiance(p,n);
            ambient += lightingScale.z*coarse*ao*max(vec3(0.),heat-light.rgb);
        }
    }
    return Lighting(ambient+direct,ambient,specular);
}

vec3 emitted(uvec2 block,vec3 albedo,float proximity) {
    float strength = worldEmission(block);
    float bright = max(albedo.r,max(albedo.g,albedo.b));
    float core = smoothstep(.07,.49,bright);
    float mask = worldKind(block)==2u ? .28+.72*core : .023+.977*core;
    return worldTint(block)*strength*strength*proximity*mask*(.65+3.4*albedo);
}

// A brick describes irradiance from a group, not necessarily the
// emitter visible at this pixel. Prefer the exact resident block.
uint surfaceLamp(vec3 p,vec3 n) {
    ivec3 cell=ivec3(floor(p-.025*n));
    Octant o=residentCell(cell);
    if (o.kind==7) return o.paint>>16;
    ivec3 front=ivec3(floor(p+.025*n));
    if (front!=cell) {
        o=residentCell(front);
        if (o.kind==7) return o.paint>>16;
    }
    uvec2 code=worldBrickSummary(cell>>2);
    if (brickModel(code)==0u || lavaBrick(code)) code=worldBrickSummary(front>>2);
    return lavaBrick(code) ? 0u : brickModel(code);
}

// Both paths provide a material sample and the geometric receiver.
// Primary pixels additionally carry vertex AO and interpolated vanilla light.
struct SurfaceHit {
    vec3 point;
    vec3 normal;
    vec3 base;
    Lab lab;
    uvec2 block;
    int id;
    float vertexAo;
    vec4 fallback;
};

// Return the same non-recursive radiance that a screen ray reads from
// opaqueLightTex. Only the camera needs a separate glossy output.
vec3 shadeSurface(SurfaceHit hit, vec3 v, bool secondaryRay, bool covered, out vec4 appearance, out float film) {
    vec3 p=hit.point, n=hit.normal, base=hit.base;
    uvec2 block=hit.block;
    Lab lab=hit.lab;
    int id=hit.id;
    float vertexAo=hit.vertexAo;
    vec4 fallback=hit.fallback;
    float proximity=coverage(p);
    if (id==15 && !hasSpec(lab)) {
        film = 0.;
        appearance = vec4(molten(base*base),0.);
        return appearance.rgb;
    }
    if (worldKind(atPoint(p+.025*n))==0u) proximity = 0.;
    if (proximity<1. && id!=0) fallback.rgb = brickLighting(p+.026*n,n,fallback.r);
    // A luminous sheet (lichen, vines) may lie within its model's
    // backing face. Only consult the air side for a tagged emitter.
    if (id==9 && worldEmission(block)==0.) block = atPoint(p+n*.025);
    bool leaves = foliageReceiver(id,block);
    vec3 indirect = vec3(0.);
    vec4 incident = fallback;
    vec3 stationary = vec3(0.);
    float ao = vertexAo;
    if (proximity>0.) {
        float contacts;
        vec4 light = sampleLight(p+n*.499,n,indirect,contacts,stationary);
        incident = mix(fallback,light,proximity);
        ao = mix(vertexAo,contacts*mix(1.,vertexAo,.42),proximity);
    }
    vec3 albedo = base*base;
    ao *= lab.ao;
    DryMaterial mat = labFinish(lab,albedo,dryMaterial(id>=32 ? 19 : id,albedo));
    film = moisten(p,n,id,block,proximity,albedo,mat);
    vec3 ns = pavingNormal(p,n,lab.normal,film);
    ns = visibleNormal(n,ns,v);
    float nv = saturate(dot(ns,v));
    float r = mat.roughness;
    Highlight h = Highlight(ns,v,mat.f0,max(1e-10,r*r*r*r));
    Lighting field = incidentLight(p,n,incident,indirect,ao,proximity,leaves && !hasSpec(lab),lab,secondaryRay,h);
    vec3 glow = emitted(block,albedo,proximity);
    if (id>=32) glow += veins(base,id==33);
    if (id==9 && proximity<1.) {
        uint slotId=worldEmission(block)>0. ? worldModel(block) : surfaceLamp(p,n);
        if (slotId!=0u && !modelLava(slotId)) {
            uint e = modelEmission(slotId);
            uvec2 source = worldSample(modelEmitterKind(slotId),slotId,e);
            glow += emitted(source,albedo,1.-proximity);
        }
    }

    glow = hasSpec(lab) ? labEmission(lab,albedo) : glow*materialScale.z;
    vec4 integral = lobe(nv,r);
    vec3 energy = reflectedFraction(integral,mat.f0);
    // For a mixed pixel, the dielectric part loses diffuse energy to
    // its own interface only. The conductor shares no diffuse lobe.
    vec3 loss = mat.metallic>0. ? reflectedFraction(integral,vec3(.043)) : energy;
    vec3 diffuse = (1.-loss)*(1.-mat.metallic)*albedo;
    vec3 shaded = glow+diffuse*(inEnd ? .00038 : .0035);
    if (worldKind(block)==KV_WATER && leaves) diffuse *= vec3(.58,.84,.91);
    shaded += diffuse*field.ambientAndSun;
    vec3 lampResponse = diffuse*lightingScale.z;
    // Screen and world rays see the same directional lamp field, including
    // moving lights. Only the camera resolves finite sources per pixel.
    vec3 radiance = shaded+lampResponse*incident.rgb+energy*field.ambient;
    if (secondaryRay) {
        appearance = vec4(radiance,0.);
        return radiance;
    }
    vec3 sharp = pavingSharp(integral,mat.f0,length(p-eye),r,film);
    if (id==0 || ((id==16 || leaves) && !hasSpec(lab))) sharp = vec3(0.);
    float width = any(greaterThan(sharp,vec3(0.))) ? max(r,1e-4) : 0.;
    // A refracted bed still supplies screen rays. Keep the roughness
    // magnitude for the filter apron but don't shade an invisible eye lobe.
    if (covered) {
        appearance = vec4(radiance,-width);
        return radiance;
    }
    vec3 localSpec = vec3(0.);
    vec3 lamps = fallback.rgb;
    if (proximity>0.) {
        vec3 fine = localRadiance(p,n,stationary,h,localSpec);
        vec3 unused=vec3(0.);
        fine+=movingLight(p+.026*n,n,false,h,localSpec,unused);
        lamps = mix(fallback.rgb,fine,proximity);
        localSpec *= proximity;
    }
    // Unlike the separate Sun and Moon, the accretion disk is already
    // in the traced environment. Only supply its broad residual here.
    vec3 beam = field.beamSpec;
    if (inEnd) beam *= 1.-min(vec3(1.),sharp/max(vec3(1e-5),energy));
    localSpec *= lightingScale.z;
    // The wide specular tail sees the reflected sky above an open
    // horizon. Retain local irradiance in interiors and below the horizon.
    vec3 broad=field.ambient;
    if (r<.72 && incident.a>0. && !inNether && (mat.metallic>0. || hasSpec(lab) || film>0.)) {
        vec3 reflected=reflect(-v,ns);
        float skyWeight=incident.a*incident.a*smoothstep(-.02,.42,reflected.y);
        float gloss=1.-smoothstep(.16,.72,r);
        broad=mix(broad,environment(reflected).rgb*ao,skyWeight*gloss*gloss);
    }
    vec3 lit = shaded+lampResponse*lamps+(beam+localSpec)+(energy-sharp)*broad;
    appearance = vec4(lit,width);
    return radiance;
}
