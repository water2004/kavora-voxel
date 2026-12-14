// Parallel glass boundaries leave the transmitted direction nearly
// unchanged. Follow that line to the opaque depth or first free water
// surface. Read colours from the palette, because the rasterized RGB at
// the pane can already include several other translucent layers.
struct Pane {
    vec3 transmittance;
    vec3 radiance;
    float water;
};

Pane panePath(vec3 pos,vec3 ray,vec3 n,int id,vec4 base,float reach,Lab lab) {
    vec3 p = eye+pos;
    ivec3 cell = ivec3(floor(p-.012*n));
    uvec2 pane = voxel(cell);
    vec3 ns=visibleNormal(n,lab.normal,-ray);
    float mu = saturate(dot(-ray,ns));
    DryMaterial mat=labFinish(lab,base.rgb*base.rgb,dryMaterial(id,base.rgb*base.rgb));
    vec3 f0=hasSpec(lab) ? mat.f0 : vec3(.04);
    vec3 f=mix(f0,vec3(1.),pow(1.-mu,5.));
    // Incoherent reflection from the two sides of a thin dielectric.
    if (mat.metallic<.5) f = 2.*f/(1.+f);
    vec3 color = (kind(pane)==5u ? pigment(pane) : vec3(.82,.89,.92));
    vec3 transmittance = mix(vec3(1.),color,id==4 ? .69 : .24);
    if (id==6) transmittance = vec3(.49,.69,.78);
    // Grey/white border texels partly obscure the view behind the pane.
    float detail = saturate((base.a-.36)*1.5625);
    vec3 front = p+n*.04;
    uvec2 v = atPoint(front);
    float open = kind(v)==0u ? 1. : skyAccess(v);
    vec3 paint = base.rgb;
    if (kind(pane)==5u && detail>.0) {
        float span = pixelSpan(length(pos))*inversesqrt(max(.001,mu));
        vec4 face = surfaceTexel(pane,fract(p-n*.006),n,span);
        paint = mix(color,face.rgb,smoothstep(.06,.35,face.a));
    }
    vec3 frost = paint*paint*(diffuseSky()*open+lampEstimate(ivec3(floor(front)),v));
    vec3 dir = reflect(ray,ns);
    if (dot(n,dir)<.001) dir=normalize(dir+n*(.001-dot(n,dir)));
    float distanceToHit;
    vec4 ssr = screenRay(pos+.015*n,dir,false,distanceToHit);
    vec3 spec = ssr.rgb;
    if (ssr.w<.999) {
        vec3 source;
        vec3 reflected = offscreen(front,dir,open,.005,48,distanceToHit,source);
        spec = mix(reflected,spec,ssr.w);
    }
    if (hasSpec(lab)) {
        float r=mat.roughness;
        float damp=weather*open*mat.porosity;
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
        uvec2 data = voxel(cell);
        uint k = kind(data);
        if (k==0u || k==2u) break;
        if (!immersed && k==3u && ray.y<-.002) {
            float surface = float(cell.y)+8./9.;
            float crossing = (surface-p.y)/ray.y;
            if (crossing>=t-.015 && crossing<min(next+.015,reach) &&
                    kind(voxel(cell+ivec3(0,1,0)))!=3u) {
                result.water = crossing;
                break;
            }
        } else if (k==5u && i!=0) {
            Hit h = Hit(data,vec3(1.),n,t,vec3(0.),0.);
            if (shapeHit(data,p-vec3(cell),inv,min(next,reach),h))
                result.transmittance *= .96*mix(vec3(1.),pigment(data),.64);
        }
        if (next>=reach || next>(ray.y<-.002 ? 40. : 9.)) break;
        cell += ivec3(lessThanEqual(planes,vec3(next)))*s;
        t = next;
    }
    return result;
}
