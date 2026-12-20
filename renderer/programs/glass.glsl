// Parallel glass boundaries leave the transmitted direction nearly
// unchanged. Follow that line to the opaque depth or first free water
// surface. Read colours from the palette, because the rasterized RGB at
// the pane can already include several other translucent layers.
struct Pane {
    vec3 transmittance;
    vec3 radiance;
    float water;
};

// A missing local cell means "outside the clip", not clear glass.
// Recover both the baked face and its outline from the section palette.
uvec2 opticalCell(ivec3 cell) {
    uvec2 v=worldLoad(cell);
    if (worldKind(v)!=0u) return v;
    Octant o=residentCell(cell);
    if (o.lod<0) return uvec2(0);
    if (o.kind==0) return worldSample(KV_AIR,0u,0u);
    return worldSample(uint(o.kind),o.paint>>16,0u);
}

Pane panePath(vec3 pos,vec3 ray,vec3 n,int id,vec4 base,float reach,Lab lab) {
    vec3 p = eye+pos;
    ivec3 cell = ivec3(floor(p-.012*n));
    uvec2 pane = opticalCell(cell);
    vec3 ns=visibleNormal(n,lab.normal,-ray);
    float mu = saturate(dot(-ray,ns));
    DryMaterial mat=labFinish(lab,base.rgb*base.rgb,dryMaterial(id,base.rgb*base.rgb));
    vec3 f0=hasSpec(lab) ? mat.f0 : vec3(.04);
    vec3 f=paneFresnel(f0,mu,mat.metallic);
    bool known=worldKind(pane)==5u && worldModel(pane)!=0u;
    // During uploads use the unblended foreground supplied by WATER.
    vec3 color = known ? worldTint(pane) : base.rgb;
    vec3 transmittance = id==6 ? vec3(.49,.69,.78) : paneTint(color,id==5);
    float detail = frameOpacity(base.a);
    vec3 front = p+n*.04;
    uvec2 v = atPoint(front);
    float open = worldKind(v)==0u ? 1. : skyAccess(v);
    vec3 paint = base.rgb;
    if (known && detail>.0) {
        float span = pixelSpan(length(pos))*inversesqrt(max(.001,mu));
        vec4 face = surfaceTexel(pane,fract(p-n*.006),n,span);
        paint = mix(color,face.rgb,smoothstep(.06,.35,face.a));
    }
    vec3 frost = paint*paint*(diffuseSky()*open+lampEstimate(ivec3(floor(front))));
    vec3 dir = reflect(ray,ns);
    if (dot(n,dir)<.001) dir=normalize(dir+n*(.001-dot(n,dir)));
    float distanceToHit;
    vec4 ssr = screenRay(pos+.015*n,dir,false,distanceToHit);
    vec3 spec = ssr.rgb;
    if (ssr.w<.999) {
        vec3 source;
        vec3 reflected = offscreen(front,dir,open,.005,int(quality.reflection_range),distanceToHit,source);
        spec = mix(reflected,spec,ssr.w);
    }
    if (hasSpec(lab)) {
        float r=mat.roughness;
        float damp=wetnessLevel*open*mat.porosity;
        spec=mix(spec,diffuseSky()*open,r*r);
        frost*=1.-.55*damp;
        frost+=labScatter(lab)*directLight()*max(0.,-dot(mainLight(),ns))*open;
        f=reflectedFraction(lobe(mu,r),f)*(1.-.3*damp);
    }
    float opacity=1.-mat.metallic;
    Pane result = Pane((1.-f)*(1.-.83*detail)*transmittance*opacity,
            (f*spec+.31*detail*frost*opacity)*lab.ao+labEmission(lab,paint*paint),0.);
    ivec3 s = mix(ivec3(-1),ivec3(1),greaterThanEqual(ray,vec3(0.)));
    vec3 inv = vec3(s)/max(abs(ray),vec3(1e-20));
    ivec3 edge = max(s,ivec3(0));
    float t = 0.;
    for (int i=0;i<64;i++) {
        vec3 planes = (vec3(cell+edge)-p)*inv;
        float next = min(planes.x,min(planes.y,planes.z));
        uvec2 data = i==0 ? pane : opticalCell(cell);
        uint k = worldKind(data);
        if (k==0u || k==2u) break;
        if (!immersed && k==3u && ray.y<-.002) {
            float surface = float(cell.y)+8./9.;
            float crossing = (surface-p.y)/ray.y;
            if (crossing>=t-.015 && crossing<min(next+.015,reach) &&
                    worldKind(opticalCell(cell+ivec3(0,1,0)))!=3u) {
                result.water = crossing;
                break;
            }
        } else if (k==5u && i!=0) {
            Hit h = Hit(data,vec3(1.),n,t,vec3(0.),0.);
            if (shapeHit(data,p-vec3(cell),inv,min(next,reach),h))
                result.transmittance *= .96*paneTint(worldModel(data));
        }
        if (next>=reach || next>=paneReach(ray)) break;
        cell += ivec3(lessThanEqual(planes,vec3(next)))*s;
        t = next;
    }
    return result;
}
