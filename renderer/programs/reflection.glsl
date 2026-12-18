// Evaluate a secondary hit without screen color, view fog, or any recursive specular term.
vec3 secondary(Hit hit, vec3 p, vec3 dir) {
    vec3 point = p + dir*hit.t;
    float span = pixelSpan(length(point-eye))*inversesqrt(max(.001,abs(dot(hit.normal,dir))));
    bool thin = worldHasSheets(hit.data);
    vec3 albedo = hit.sheet;
    Lab lab=unpainted(hit.normal);
    if (!thin) {
        vec3 local=fract(point-.001*hit.normal);
        vec4 texel = surfaceTexel(hit.data,local,hit.normal,span);
        lab=faceLab(worldModel(hit.data),faceIndex(hit.normal),local,hit.normal,dir,span);
        albedo = mix(worldAlbedo(hit.data),texel.rgb,smoothstep(.08,.6,texel.a));
    }
    if (!hasSpec(lab) && worldAreaSource(hit.data)) return transmission(hit)*molten(albedo*albedo);
    vec3 bounce;
    float ao;
    vec4 incident = sampleLight(point+.499*hit.normal,hit.normal,bounce,ao,false);
    Highlight h=Highlight(lab.normal,-dir,vec3(0.),0.);
    Lighting field = incidentLight(hit.data,point,hit.normal,incident,bounce,ao*lab.ao,1.,
            !hasSpec(lab) && (thin || worldKind(hit.data)==4u),labScatter(lab),true,h);
    if (hasSpec(lab)) {
        vec3 paint=albedo*albedo;
        DryMaterial m=labFinish(lab,paint,dryMaterial(1,paint));
        vec3 k=reflectedFraction(lobe(dot(lab.normal,-dir),m.roughness),m.f0);
        return transmission(hit)*((1.-m.metallic)*(1.-k)*paint*field.total+k*field.ambient+labEmission(lab,paint));
    }
    uint family = veinType(worldModel(hit.data),hit.normal);
    vec3 glow = family==0u ? vec3(0.) : veins(albedo,family==3u);
    albedo *= albedo;
    return transmission(hit)*(albedo*field.total+materialScale.z*(emitted(hit.data,albedo,1.)+glow));
}

// Continue a local traversal into observed surface intervals. The eye
// distance is excluded here. No fog from a camera view is reflected.
vec3 offscreen(vec3 origin, vec3 d, float open, float sigma, int limit,
               out float distanceToHit, out vec3 source) {
    Hit h = trace(origin,d,limit,false);
    bool hit = worldKind(h.data)!=0u;
    bool observed = terrain.ring.z!=0 && terrestrial;
    float local = observed ? coverage(origin) : 1.;
    float weight = 0.;
    vec3 nearColor = vec3(0.);
    if (hit) {
        weight = observed ? min(local,coverage(origin+d*h.t))*
            (1.-smoothstep(.74,1.,h.t/float(limit))) : 1.;
        if (weight>0.) {
            nearColor = aerialTerrain(secondary(h,origin,d),d,h.t,origin.y+float(viewOrigin.y),true);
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

#include "shelf.glsl"

// Perspective divides map a ray to a straight NDC segment. Parameterize it
// by the dominant pixel component, keeping reverse Z affine along the line.
// Advance to tile boundaries only when the complete interval lies in front.
vec4 screenRay(vec3 pos,vec3 d,bool transmission,out float distanceAlongRay) {
    distanceAlongRay = 0.;
    vec4 a = vp*vec4(pos,1.);
    vec4 b = vp*vec4(d,0.);
    float reach = min(transmission ? 24. : 192., (a.w-.06)/max(.00001,-b.w));
    if (reach<.08) return vec4(0.);
    vec4 end = a+reach*b;
    vec3 start = a.xyz/a.w;
    vec3 delta = end.xyz/end.w-start;
    start.xy = (.5+.5*start.xy)*screen;
    delta.xy *= .5*screen;
    float lengthPx = max(abs(delta.x),abs(delta.y));
    if (lengthPx < 1.) {
        if (!transmission || any(lessThan(start.xy,vec2(0.))) ||
                any(greaterThanEqual(start.xy,vec2(screen)))) return vec4(0.);
        // A nearly axial ray stays in one pixel, even over a deep bed.
        ivec2 p = ivec2(start.xy);
        float z = texelFetch(solidDepth,p,0).r;
        if (z<=0.) return vec4(0.);
        float path = dot(reconstruct(pixelUv(p),z)-pos,d);
        if (path<.03 || path>reach) return vec4(0.);
        distanceAlongRay = path;
        return vec4(texelFetch(opaqueLightTex,p,0).rgb,1.-smoothstep(.8*reach,reach,path));
    }
    delta /= lengthPx;
    vec2 advance = step(vec2(0.),delta.xy);
    vec2 inv = (advance*2.-1.)/max(abs(delta.xy),vec2(1e-6));
    float t = .65;
    int lod = 5;
    for (int i=0;i<(transmission ? 45 : 72);i++) {
        vec3 cur = start+t*delta;
        if (t>=lengthPx || any(lessThan(cur.xy,vec2(0.))) || any(greaterThanEqual(cur.xy,vec2(screen)))) break;
        ivec2 tile = ivec2(cur.xy)>>lod;
        vec2 exitAt = ((vec2(tile)+advance)*float(1<<lod)-start.xy)*inv;
        float finish = min(lengthPx,min(exitAt.x,exitAt.y));
        float closest = lod==0 ? texelFetch(solidDepth,tile,0).r : imageLoad(hierarchyImage,tile+shelf(lod)).r;
        float zFar = min(cur.z,start.z+finish*delta.z);
        if (closest<=zFar) {
            t = max(t,finish)+.004;
            lod = min(8,lod+1);
            continue;
        }
        if (lod>0) {
            lod--;
            continue;
        }
        vec2 uv = pixelUv(tile);
        vec3 hit = reconstruct(uv,closest);
        float travel = dot(hit-pos,d);
        distanceAlongRay = max(0.,travel);
        float error = length(hit-(pos+travel*d));
        float pixelWorld = length(hit)/(float(screen.y)*viewMagnification());
        float thickness = max(.09,pixelWorld*3.5);
        if (travel < .055 && t < 4.) {
            t = max(t,finish)+.004;
            continue;
        }
        if (travel < .03 || error>3.*thickness) break;
        float supportWeight = 1.;
        if (transmission) {
            // A submerged point particle can span dozens of refracted pixels when
            // hit by nearly tangent rays. Require a resolved depth surface.
            vec4 support = textureGather(solidDepth,uv+.5/vec2(screen),0);
            vec4 opposite = textureGather(solidDepth,uv-.5/vec2(screen),0);
            float eps = closest*max(.004,.025/max(a.w,1.));
            vec4 agreeing = vec4(lessThan(abs(support-closest),vec4(eps)))+
                vec4(lessThan(abs(opposite-closest),vec4(eps)));
            float tolerance = max(.035,pixelWorld*2.5);
            supportWeight = smoothstep(3.,6.,dot(agreeing,vec4(1.)))*
                (1.-smoothstep(.65*tolerance,1.25*tolerance,error))*
                (1.-smoothstep(.8*reach,reach,travel));
            if (supportWeight<=0.) break;
        }
        float edge = .5-max(abs(uv.x-.5),abs(uv.y-.5));
        float confidence = smoothstep(0.,.056,edge)*(1.-smoothstep(thickness,3.*thickness,error));
        vec3 color = texelFetch(opaqueLightTex,tile,0).rgb;
        if (!transmission) color = aerialTerrain(color,d,travel,pos.y+worldPosition.y,true);
        return vec4(color,confidence*supportWeight);
    }
    return vec4(0.);
}
