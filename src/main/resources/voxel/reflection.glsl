// Evaluate a secondary hit without screen color, view fog, or any recursive specular term.
vec3 secondary(Hit hit, vec3 p, vec3 dir) {
    vec3 point = p + dir*hit.t;
    float lod = clamp(log2(max(1.,length(point-eye)*32./float(screen.y))),0.,3.);
    vec4 texel = surfaceTexel(hit.data,fract(point-.001*hit.normal),hit.normal,lod);
    vec3 albedo = mix(averageBase(hit.data),texel.rgb,smoothstep(.08,.6,texel.a));
    vec3 bounce;
    float ao;
    vec4 incident = sampleLight(point+.499*hit.normal,hit.normal,bounce,ao);
    return transmission(hit)*diffuseRadiance(albedo*albedo,hit.data,point,hit.normal,incident,bounce,ao,1.,kind(hit.data)==4u,true);
}

// Continue a local traversal into observed surface intervals. The eye
// distance is excluded here. No fog from a camera view is reflected.
vec3 offscreen(vec3 origin, vec3 d, float open, float sigma, int limit,
               out float distanceToHit, out vec3 source) {
    Hit h = trace(origin,d,limit,false);
    if (kind(h.data)!=0u) {
        source = vec3(1.,.27,.01);
        distanceToHit = h.t;
        return airPerspective(secondary(h,origin,d),d,h.t);
    }
    float start = max(1.,min(float(limit),h.t));
    TerrainHit far = distantRay(origin,d,start,1920.,192);
    if (far.t>=0.) {
        source = vec3(.86,.06,.73);
        distanceToHit = far.t;
        vec3 p = origin+d*far.t;
        vec3 surface = distantSurface(far,p,d);
        vec3 radiance = aerialTerrain(surface,d,far.t,origin.y+float(originFrame.y));
        return transmission(h)*mix(radiance,skyAir(d,solar,weather),terrainFade(p,d,far.t));
    }
    source = vec3(.08,.22,.95);
    distanceToHit = -1.;
    return reflectedSky(d,sigma)*open*transmission(h);
}

// Integer pixel coordinates in the packed min-distance hierarchy.
ivec2 shelf(int lod) {
    ivec2 size = ((screen+15)/16)*8;
    int x = lod==2 ? 0 : lod==3 ? size.x/2 : 3*size.x/4;
    return lod==1 ? ivec2(0) : ivec2(x,size.y);
}

// Perspective divides map a ray to a straight NDC segment. Parameterize it
// by the dominant pixel component, keeping reverse Z affine along the line.
// Advance to tile boundaries only when the complete interval lies in front.
vec4 screenRay(vec3 pos,vec3 d,bool transmission,out float distanceAlongRay) {
    distanceAlongRay = 0.;
    vec4 a = vp*vec4(pos,1.);
    vec4 b = vp*vec4(d,0.);
    float reach = min(transmission ? 16. : 192., (a.w-.06)/max(.00001,-b.w));
    if (reach<.08) return vec4(0.);
    vec4 end = a+reach*b;
    vec3 start = a.xyz/a.w;
    vec3 delta = end.xyz/end.w-start;
    start.xy = (.5+.5*start.xy)*screen;
    delta.xy *= .5*screen;
    float lengthPx = max(abs(delta.x),abs(delta.y));
    if (lengthPx < 1.) return vec4(0.);
    delta /= lengthPx;
    vec2 advance = step(vec2(0.),delta.xy);
    vec2 inv = (advance*2.-1.)/max(abs(delta.xy),vec2(1e-6));
    float t = .65;
    int lod = transmission ? 3 : 2;
    for (int i=0;i<(transmission ? 45 : 72);i++) {
        vec3 cur = start+t*delta;
        if (t>=lengthPx || any(lessThan(cur.xy,vec2(0.))) || any(greaterThanEqual(cur.xy,vec2(screen)))) break;
        ivec2 tile = ivec2(cur.xy)>>lod;
        vec2 exitAt = ((vec2(tile)+advance)*float(1<<lod)-start.xy)*inv;
        float finish = min(lengthPx,min(exitAt.x,exitAt.y));
        float closest = lod==0 ? texelFetch(solidDepth,tile,0).r : texelFetch(hierarchyTex,tile+shelf(lod),0).r;
        float zFar = min(cur.z,start.z+finish*delta.z);
        if (closest<=zFar) {
            t = max(t,finish)+.004;
            lod = min(4,lod+1);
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
        float pixelWorld = length(hit)/float(screen.y);
        float thickness = max(.09,pixelWorld*3.5);
        if (travel < .055 && t < 4.) {
            t = max(t,finish)+.004;
            continue;
        }
        if (travel < .03 || error>3.*thickness) break;
        if (transmission) {
            // A submerged point particle can span dozens of refracted pixels when
            // hit by nearly tangent rays. Require a resolved depth surface.
            vec4 support = textureGather(solidDepth,uv+.5/vec2(screen),0);
            vec4 opposite = textureGather(solidDepth,uv-.5/vec2(screen),0);
            float eps = closest*max(.004,.025/max(a.w,1.));
            vec4 agreeing = vec4(lessThan(abs(support-closest),vec4(eps)))+
                vec4(lessThan(abs(opposite-closest),vec4(eps)));
            if (dot(agreeing,vec4(1.))<5. || error>max(.035,pixelWorld*2.5)) break;
        }
        float edge = .5-max(abs(uv.x-.5),abs(uv.y-.5));
        float confidence = smoothstep(0.,.056,edge)*(1.-smoothstep(thickness,3.*thickness,error));
        vec3 color = texelFetch(opaqueLightTex,tile,0).rgb;
        if (!transmission) color = airPerspective(color,d,travel);
        return vec4(color,confidence);
    }
    return vec4(0.);
}
