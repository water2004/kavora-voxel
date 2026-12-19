// Evaluate a secondary hit without screen color, view fog, or any recursive specular term.
vec3 hitRadiance(Hit hit, vec3 p, vec3 dir) {
    vec3 point = p + dir*hit.t;
    float span = pixelSpan(length(point-eye))*inversesqrt(max(.001,abs(dot(hit.normal,dir))));
    uint model = worldModel(hit.data);
    vec3 albedo = hit.sheet;
    Lab lab=unpainted(hit.normal);
    if (!worldHasSheets(hit.data)) {
        vec3 local=fract(point-.001*hit.normal);
        vec4 texel = sampleFace(model,local,hit.normal,dir,span,modelColorMultiplier(model),lab);
        albedo = mix(worldAlbedo(hit.data),texel.rgb,smoothstep(.08,.6,texel.a));
    }
    int tag = int(modelSurfaceTag(model,faceIndex(hit.normal)));
    int id = worldAreaSource(hit.data) ? 15 : opaqueSurfaceId(tag);
    uvec2 outside = atPoint(point+.025*hit.normal);
    vec4 fallback = vec4(0.,0.,0.,skyAccess(outside));
    SurfaceHit receiver = SurfaceHit(point,hit.normal,albedo,lab,hit.data,id,1.,fallback);
    vec4 appearance;
    float film;
    return shadeSurface(receiver,-dir,true,false,appearance,film);
}

// Continue a local traversal into observed surface intervals. The eye
// distance is excluded here. No fog from a camera view is reflected.
vec3 offscreen(vec3 origin, vec3 d, float open, float sigma, int limit,
               out float distanceToHit, out vec3 source) {
    bool observed = terrain.ring.z!=0 && terrestrial;
    float local = observed ? coverage(origin) : 1.;
    Hit h = emptyHit();
    if (local>0.) h = trace(origin,d,limit,false);
    bool hit = worldKind(h.data)!=0u;
    float weight = 0.;
    vec3 nearColor = vec3(0.);
    if (hit) {
        weight = observed ? min(local,coverage(origin+d*h.t))*
            (1.-smoothstep(.74,1.,h.t/float(limit))) : 1.;
        if (weight>0.) {
            nearColor = aerialTerrain(transmission(h)*hitRadiance(h,origin,d),d,h.t,origin.y+float(viewOrigin.y),true);
            if (weight>=1.) {
                source = vec3(1.,.27,.01);
                distanceToHit = h.t;
                return nearColor;
            }
        }
    }
    // Search the overlap again where the local hit is losing support.
    // The coarse path must also exist before a 16 m page is retired.
    float start = max(.1,local*min(float(limit),h.t)-16.);
    vec3 farColor = terrainReflection(origin,d,start,open,sigma,distanceToHit,source);
    farColor *= mix(vec3(1.),transmission(h),local);
    if (weight>0.) {
        source = mix(source,vec3(1.,.27,.01),weight);
        distanceToHit = distanceToHit<0. ? h.t/weight : mix(distanceToHit,h.t,weight);
    }
    return mix(farColor,nearColor,weight);
}

#include "screen_trace.glsl"

vec4 screenRay(vec3 pos,vec3 d,bool transmission,out float distanceAlongRay,bool prepared,uint address) {
    distanceAlongRay = 0.;
    ScreenLine line = screenLine(pos,d,transmission);
    if (!prepared) address = screenCrossing(line,pos,d,transmission);
    if (address==0u) return vec4(0.);
    uint i = address-1u;
    ivec2 tile = ivec2(i%uint(screen.x),i/uint(screen.x));
    float closest = texelFetch(solidDepth,tile,0).r;
    vec2 uv = pixelUv(tile);
    vec3 hit = reconstruct(uv,closest);
    float reach = line.reach;
    float travel = dot(hit-pos,d);
    if (line.lengthPx<1.) {
        if (closest<=0. || travel<.03 || travel>reach) return vec4(0.);
        distanceAlongRay = travel;
        return vec4(texelFetch(opaqueLightTex,tile,0).rgb,1.-smoothstep(.8*reach,reach,travel));
    }
    distanceAlongRay = max(0.,travel);
    float error = length(hit-(pos+travel*d));
    float pixelWorld = length(hit)/(float(screen.y)*viewMagnification());
    float thickness = max(.09,pixelWorld*3.5);
    if (travel < .03 || error>3.*thickness) return vec4(0.);
    float supportWeight = 1.;
    if (transmission) {
        // A submerged point particle can span dozens of refracted pixels when
        // hit by nearly tangent rays. Require a resolved depth surface.
        vec4 support = textureGather(solidDepth,uv+.5/vec2(screen),0);
        vec4 opposite = textureGather(solidDepth,uv-.5/vec2(screen),0);
        float eps = closest*max(.004,.025/max(line.w,1.));
        vec4 agreeing = vec4(lessThan(abs(support-closest),vec4(eps)))+
            vec4(lessThan(abs(opposite-closest),vec4(eps)));
        float tolerance = max(.035,pixelWorld*2.5);
        supportWeight = smoothstep(3.,6.,dot(agreeing,vec4(1.)))*
            (1.-smoothstep(.65*tolerance,1.25*tolerance,error))*
            (1.-smoothstep(.8*reach,reach,travel));
        if (supportWeight<=0.) return vec4(0.);
    }
    vec3 color = texelFetch(opaqueLightTex,tile,0).rgb;
    // A valid submerged receiver stays valid through the last pixel.
    if (transmission) return vec4(color,supportWeight);
    float edge = .5-max(abs(uv.x-.5),abs(uv.y-.5));
    float confidence = smoothstep(0.,.056,edge)*(1.-smoothstep(thickness,3.*thickness,error));
    return vec4(aerialTerrain(color,d,travel,pos.y+worldPosition.y,true),confidence);
}

vec4 screenRay(vec3 pos,vec3 d,bool transmission,out float distanceAlongRay) {
    return screenRay(pos,d,transmission,distanceAlongRay,false,0u);
}
