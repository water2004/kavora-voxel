#include "emission.glsl"
#include "ridge.glsl"
#include "atlas.glsl"
#include "finish.glsl"
#include "lab_trace.glsl"
#ifndef SKY_BACKGROUND
#include "glow.glsl"
#endif


vec3 unpackTerrain(uint color) {
    return vec3((color>>11)&31u,(color>>5)&63u,color&31u) / vec3(31.,63.,31.);
}

bool columnWater(TerrainHit hit) { return columnKind(hit.data)==3; }

vec3 terrainAlbedo(TerrainHit hit,vec3 p,vec3 ray,out Lab lab) {
    lab=unpainted(hit.n);
    vec3 base=unpackTerrain(hit.data.y);
    uint id=hit.materials;
    if (id==0u) return base*base;
    // Tint was measured on the upward-facing sprite. Preserve it for
    // the grass overlay, with the original untinted dirt showing through.
    float grey = float(palette[id].info.x>>24)/255.;
    vec3 tint = clamp(base/max(.04,grey),vec3(0.),vec3(1.));
    float pitch = 2.*length(inverseVP[1].xyz)/float(screen.y);
    float span = length(p-eye)*pitch*inversesqrt(max(.06,abs(dot(hit.n,ray))));
    vec3 uv = fract(p-hit.n*.0005);
    int face = faceIndex(hit.n);
    vec4 texel = blockFace(id,face,uv,span,tint);
    lab=faceLab(id,face,uv,hit.n,ray,span);
    float coverage = smoothstep(.04,.6,texel.a);
    // At grazing angles most canopy footprints include alpha holes.
    // Preserve the mean colour measured on covered texels.
    if (columnKind(hit.data)==4) coverage *= .48*smoothstep(.32,.8,texel.a);
    vec3 color = mix(base,texel.rgb,coverage);
    return color*color;
}

vec3 terrainEmitter(uint materials,vec3 base) {
    uint id = materials&65535u;
    if (id==0u) return base;
    float level = float(palette[id].info.z>>28)/15.;
    return unpackUnorm4x8(palette[id].info.x).rgb*(level*lampGain(level));
}

// Lights below ceilings are still present. Restrict the local query to
// intersecting chunks, then reject by distance to each emitting cube.
vec3 distantLights(vec3 p,vec3 n) {
    ivec2 start=(ivec2(floor(p.xz))+originFrame.xz-8)>>4;
    vec3 sum=vec3(0.);
    for (int i=0;i<4;i++) {
        ivec2 chunk=start+ivec2(i&1,i>>1);
        int base=terrainPage(chunk);
        if (base<0) continue;
        int count=int(terrain.words[base+5]);
        if (count==0) continue;
        int list=base+int(terrain.words[base+6]);
        for (int j=0;j<count;j++) {
            int at=list+2*j;
            int key=int(terrain.words[at]);
            int side=1<<(key>>20);
            ivec3 cell=ivec3(chunk.x*16+(key&15),bitfieldExtract(key,8,12),chunk.y*16+((key>>4)&15));
            vec3 c=vec3(cell-originFrame.xyz);
            vec3 delta=clamp(p,c+.5,c+float(side)-.5)-p;
            float r2=dot(delta,delta);
            if (r2>=64.) continue;
            float inv=inversesqrt(.75+r2);
            float cosine=.53+.47*max(0.,(dot(n,delta)+.5)*inv);
            if (r2>2.) {
                vec3 middle=p+.5*delta;
                ivec3 point=ivec3(floor(middle))+originFrame.xyz;
                int other=terrainPage(point.xz>>4);
                if (other>=0) {
                    Octant wall=octantAt(other,point,false);
                    float y=middle.y+float(originFrame.y);
                    if (wall.kind>1 && wall.kind!=7 && wall.kind!=3 && wall.low<=y && wall.high>y+.03)
                        cosine*=wall.kind==4 ? .56 : .16;
                }
            }
            uint paint=terrain.words[at+1];
            float w=(1.-r2/64.)*inv;
            vec3 flux=terrainEmitter(paint>>16,unpackTerrain(paint));
            sum+=(w*w*min(float(side),2.25/inv))*cosine*flux;
        }
    }
    float peak=max(sum.r,max(sum.g,sum.b));
    return lightingScale.z*.68*sum/(1.+.37*peak);
}

// Integrate the nearby rim of the visible hemisphere. Use the column
// directly outside the face for lateral samples, including at chunk seams.
float columnAmbient(vec3 p,vec3 n) {
    vec3 v = p+n*.002;
    ivec2 origin = ivec2(floor(v.xz))+originFrame.xz;
    vec2 f = fract(v.xz);
    float y = v.y+float(originFrame.y);
    bool top = n.y>.5;
    float occlusion = 0.;
    for (int i=0;i<4;i++) {
        ivec2 d = ivec2((i&1)==0,(i&1)!=0)*(i<2 ? 1 : -1);
        float cosine = dot(vec2(d),n.xz);
        if (cosine<0.) continue;
        ivec2 col = origin+d;
        int page=terrainPage(col>>4);
        if (page<0 || float(int(terrain.words[page+2]))<=y) continue;
        Octant wall=octantAt(page,ivec3(col.x,int(floor(y)),col.y),false);
        if (wall.kind<2 || wall.kind==3 || wall.kind==5 || wall.low>y+1.5) continue;
        float h=wall.high-y;
        if (h<=0.) continue;
        float edge = .5+dot(.5-f,vec2(d));
        float w = h/(h+.23+2.1*edge);
        occlusion += w*(top ? .36 : .32+.23*cosine);
    }
    return mix(1.,max(.42,1.-occlusion),materialScale.y);
}

// One shallow-water model for persistent terrain and for a bottom
// beyond the screen and the local volume. It includes both water paths.
vec3 columnBody(uvec3 data,vec3 ray,vec3 L,vec3 ambient,vec3 sun,out float path) {
    float depth = max(.5,columnTop(data)-columnGround(data));
    vec3 dir = refract(vec3(ray.x,-abs(ray.y),ray.z),vec3(0.,1.,0.),WATER_ETA);
    path = min(32.,depth/(-dir.y));
    vec3 bent = refractedSun(L);
    vec3 incident = ambient*exp(-WATER_EXTINCTION*(depth*1.24));
    incident += sun*bent.y*waterBeamThrough(L,bent,depth/bent.y);
    vec3 bottom = unpackTerrain(data.y>>16);
    return bottom*bottom*incident*exp(-WATER_EXTINCTION*path)
        + waterScatter(dir,path,ambient,vec3(0.),sun,L);
}

// A single environment reflection also closes the path at secondary
// hits. No recursive screen reads, fog or previous eye reflection.
vec3 distantFinish(Lab lab,vec3 paint,vec3 n,vec3 ray,vec3 L,vec3 ambient,vec3 sun,float open) {
    vec3 ns=visibleNormal(n,lab.normal,-ray);
    DryMaterial mat=labFinish(lab,paint,dryMaterial(1,paint));
    float wet=terrestrial ? max(weather,endFlash.x)*open*max(0.,n.y) : 0.;
    vec3 albedo=paint*(1.-(.19+.43*mat.porosity)*wet*(1.-mat.metallic));
    float coat=wet*(.34-.24*mat.porosity);
    vec3 f0=filmFresnel(mat,coat);
    float r=mix(mat.roughness,min(.18+.31*mat.porosity*mat.porosity,mat.roughness),coat);
    vec3 energy=reflectedFraction(lobe(dot(ns,-ray),r),f0);
    vec3 reflection=mix(environment(reflect(ray,ns)).rgb*lab.ao*open,ambient,r);
    Highlight h=Highlight(ns,-ray,f0,max(1e-10,r*r*r*r));
    float nl=dot(ns,L);
    float diffuse=max(0.,nl)+labScatter(lab)*max(0.,-nl)*(.36+.52*pow(saturate(dot(L,ray)),4.));
    vec3 spec=sun*ggx(h,L,inEnd ? .096 : SUN_RADIUS*SUN_RADIUS)*max(0.,nl)*open;
    vec3 incident=ambient+sun*diffuse*open+(inEnd ? .00038 : .0035);
    return (1.-mat.metallic)*(1.-energy)*albedo*incident+reflection*energy+spec+labEmission(lab,paint);
}

#ifndef SKY_BACKGROUND
// The End needs finite undersides lit by the all-sky field. There is
// no terrestrial cloud reconstruction or distant ocean reflection here.
vec3 islandSurface(TerrainHit hit, vec3 p, vec3 ray) {
    vec3 n = hit.n;
    vec3 light = mainLight();
    float cosine = max(dot(n,light),0.);
    vec3 ambient = endDome(n);
    float shadow = cosine>0. ? mix(1.,ridgeLight(p+.026*n,light,0.),materialScale.x) : 0.;
    vec3 sun = directLight()*shadow;
    if (columnWater(hit)) {
        float path;
        vec3 body = columnBody(hit.data,ray,light,ambient,sun,path);
        return mix(body,environment(reflect(ray,n)).rgb,waterFresnel(saturate(dot(-ray,n))));
    }
    Lab lab;
    vec3 albedo = terrainAlbedo(hit,p,ray,lab);
    if (hit.overhead) ambient *= .78;
    if (hit.lod==0) ambient *= columnAmbient(p,n);
    if (lab.maps!=0u) {
        ambient *= mix(1.,lab.ao,materialScale.y);
        cosine=max(0.,dot(lab.normal,light));
        if (hasSpec(lab)) return distantFinish(lab,albedo,n,ray,light,ambient,sun,1.);
    }
    vec3 lit = albedo*(ambient+sun*cosine+.00038);
    uint material = hit.materials;
    if (columnKind(hit.data)==7)
        lit += materialScale.z*(vec3(.22)+3.*albedo)*terrainEmitter(material,sqrt(albedo));
    if (material!=0u && veinType(material,n)==3u) lit += materialScale.z*veins(sqrt(albedo),true);
    return lit;
}
#endif

// Shared lighting for a camera hit or an off-screen reflection. Return
// surface radiance only. The caller knows the length and direction of air.
vec3 terrainDiffuse(TerrainHit hit, vec3 p, vec3 ray) {
#ifndef SKY_BACKGROUND
    if (inEnd) return islandSurface(hit,p,ray);
#endif
    vec3 L = mainLight();
    vec3 n = hit.n;
    int type = columnKind(hit.data);
    bool leaves = type==4;
    bool water = columnWater(hit);
    float cosine = max(dot(n,L),0.);
    if (leaves) cosine = .23+.63*abs(dot(n,L));
    vec3 light = directLight();
    float visibility = mix(1.,ridgeLight(p+.026*n,L,0.),materialScale.x);
    if (L.y>.04 && visibility>0.) visibility *= cloudLight(positionTime.xyz+p-eye,L,secondsNow,weather);
    vec3 sun = light*visibility;
    float open = hit.overhead ? .60 : leaves ? .71 : 1.;
    vec3 ambient = airDiffuse()*(.59+.33*n.y)*open;
    if (water) {
        float path;
        return columnBody(hit.data,ray,L,ambient,sun,path);
    }
    if (hit.lod==0 && !leaves) ambient *= columnAmbient(p,n);
    if (hit.lod==0 && type!=7) ambient += distantLights(p,n);
    Lab lab;
    vec3 pigment = terrainAlbedo(hit,p,ray,lab);
    if (lab.maps!=0u) {
        ambient *= mix(1.,lab.ao,materialScale.y);
        cosine=max(0.,dot(lab.normal,L));
        if (hasSpec(lab)) return distantFinish(lab,pigment,n,ray,L,ambient,sun,open);
    }
    uint id = hit.materials&65535u;
    if (type==7 && (palette[id].info.z&(1u<<26u))!=0u) return molten(pigment);
    vec3 lit = pigment*(ambient+sun*cosine*open+.0035);
    if (type==7) lit += materialScale.z*(vec3(.22)+3.*pigment)*terrainEmitter(hit.materials,sqrt(pigment));
    return lit;
}

// Continue the low-altitude part of the 124 m froxel integration over
// long distances. Integrate a falling density profile along a linear ray.
// A coverage fade represents extra aerial extinction. Even at zero
// visibility it cannot expose the sky, a disc or a cloud behind the hit.
vec3 aerialTerrain(vec3 Lout,vec3 ray,float meters,float fromHeight,float fade) {
#ifndef SKY_BACKGROUND
    if (inEnd && meters>508.) {
        float h = fromHeight+.5*(meters+508.)*ray.y;
        float density = .00034+.00082*exp(-.020*abs(h-53.));
        float tau = (meters-508.)*density;
        vec3 sky = max(vec3(0.),airDiffuse()+.45*(endGradient()*ray));
        float mu = min(1.,dot(ray,solar));
        vec3 beam = directLight()*vec3(.47,.45,.84)*(.17*pow(1.2025-.9*mu,-1.5)
                  +.014*pow(1.6561-1.62*mu,-1.5));
        Lout = mix(.91*(sky+beam),Lout,exp(-tau));
    }
#endif
    if (!terrestrial) return fade>0. ? mix(Lout,environment(ray).rgb,fade) : Lout;
    vec3 a = airPerspective(Lout,ray,meters);
    if (meters<=124. && fade<=0.) return a;
    float d = max(0.,meters-124.);
    float h0 = max(0.,fromHeight+124.*ray.y-64.);
    float h1 = max(0.,fromHeight+meters*ray.y-64.);
    float dh = abs(h0-h1)/132.;
    float mass = d*exp(-min(h0,h1)/132.)*(dh<.01 ? 1.-dh*.5 : (1.-exp(-dh))/dh);
    float dawn = smoothstep(-.13,.03,solar.y)*(1.-smoothstep(.17,.56,solar.y));
    float transmission = exp(-mistScale.x*mass*(.00072+.0035*weather+.00065*dawn));
    vec3 source = skyAir(ray,solar,weather);
    return mix(source,a,transmission*(1.-fade));
}

// The coverage distance is measured in chunks. Use the same world-space
// boundary for the raster cutoff, distant surfaces and reflected rays.
float knownBeyond(vec2 localXZ,vec2 dir) {
    if (terrain.ring.z==0) return 0.;
    vec2 q = (localXZ+dir*4.+vec2(originFrame.xz-terrain.ring.xy*16))/16.+127.5;
    if (any(greaterThan(abs(q-127.5),vec2(127.5)))) return 0.;
    ivec2 c = min(ivec2(q),ivec2(254));
    vec2 f = q-vec2(c);
    vec4 v = vec4(imageLoad(ridgeImage,marginAt(c)).r,
                  imageLoad(ridgeImage,marginAt(c+ivec2(1,0))).r,
                  imageLoad(ridgeImage,marginAt(c+ivec2(0,1))).r,
                  imageLoad(ridgeImage,marginAt(c+ivec2(1,1))).r);
    float margin = mix(mix(v.x,v.y,f.x),mix(v.z,v.w,f.x),f.y);
    return smoothstep(.5,3.85,margin);
}

// Hide the floor cut at the edge of the observed world over one vertical
// section. An upward ray terminating on a tree or ridge is still occluded
// even when there is no data on the far side of that surface.
float coverageHaze(vec3 p,vec3 ray,float meters) {
    float floorWeight = terrestrial ? smoothstep(0.,16.,-ray.y*meters) : 1.;
    if (floorWeight<=0.) return 0.;
    vec2 heading = ray.xz/max(length(ray.xz),.0001);
    return floorWeight*(1.-knownBeyond(p.xz,heading));
}

float terrainFade(vec3 p, vec3 ray, float meters) {
    float horizontal = length(ray.xz);
    float fade = coverageHaze(p,ray,meters);
    return max(fade,smoothstep(1550.,1920.,meters*horizontal));
}

// Account for each interface exactly once in the overlap between
// Sodium and the observed landscape. The near walk also checks water.
float paneReach(vec3 ray) { return ray.y<-.002 ? 40. : 9.; }

float rasterPaneEnd(ivec2 pixel,vec3 ray) {
    float depth=texelFetch(depthTex,pixel,0).r;
    if (!hasMaterials || depth<=texelFetch(solidDepth,pixel,0).r) return 0.;
    int id=transparentSurfaceId(texelFetch(translucentMaterial,pixel,0));
    if (id!=4 && id!=5 && id!=6) return 0.;
    return length(reconstruct(pixelUv(pixel),depth))+paneReach(ray);
}

vec3 paneFresnel(vec3 f0,float mu,float metal) {
    vec3 f=mix(f0,vec3(1.),pow(1.-mu,5.));
    return metal<.5 ? 2.*f/(1.+f) : f;
}

// The background includes aerial perspective. Leave in-scatter between
// the eye and the first interface outside the transmission operator.
vec3 glaze(Glazing glass,vec3 origin,vec3 ray,vec3 background) {
    if (glass.t<0.) return background;
    vec3 p=origin+glass.t*ray, n=glass.n;
    float mu=saturate(-dot(n,ray));
    float span=pixelSpan(glass.t)*inversesqrt(max(.001,mu));
    vec3 local=fract(p-.006*n);
    int face=faceIndex(n);
    vec4 texel=blockFace(glass.id,face,local,span,vec3(1.));
    Lab lab=faceLab(glass.id,face,local,n,ray,span);
    vec3 ns=visibleNormal(n,lab.normal,-ray);
    mu=saturate(-dot(ns,ray));
    vec3 paint=texel.rgb*texel.rgb;
    DryMaterial mat=labFinish(lab,paint,dryMaterial(4,paint));
    vec3 f=paneFresnel(hasSpec(lab) ? mat.f0 : vec3(.04),mu,mat.metallic);
    vec3 spec=environment(reflect(ray,ns)).rgb;
    if (hasSpec(lab)) {
        spec=mix(spec,airDiffuse(),mat.roughness*mat.roughness);
        f=reflectedFraction(lobe(mu,mat.roughness),f);
    }
    float frame=frameOpacity(texel.a), dielectric=1.-mat.metallic;
    vec3 tr=glass.through*paneTint(glass.id)*(1.-f)*(1.-.83*frame)*dielectric;
    vec3 edge=paint*airDiffuse();
    vec3 front=(f*spec+.31*frame*edge*dielectric)*lab.ao+labEmission(lab,paint);
    float h=origin.y+float(originFrame.y);
    vec3 lit=aerialTerrain(front,ray,glass.t,h,0.)
        +tr*(background-aerialTerrain(vec3(0.),ray,glass.t,h,0.));
    return mix(max(vec3(0.),lit),background,terrainFade(p,ray,glass.t));
}

// Both the observed water itself and the local water surface query the
// same landscape. Apply atmosphere to the reflected segment only.
vec3 terrainReflection(vec3 origin,vec3 d,float start,float open,float sigma,
                       out float distanceToHit,out vec3 source) {
    Glazing glass;
    TerrainHit far = traceTerrain(origin,d,start,1920.,192,false,0.,glass);
    if (far.t>=0.) {
        source = vec3(.86,.06,.73);
        distanceToHit = far.t;
        vec3 p = origin+d*far.t;
        vec3 surface = terrainDiffuse(far,p,d);
        if (columnWater(far)) {
            // A secondary water hit ends with a filtered environment.
            float f = waterFresnel(saturate(dot(far.n,-d)));
            surface = mix(surface,reflectedSky(reflect(d,far.n),.022+.022*weather),f);
        }
        float fade = terrainFade(p,d,far.t);
        vec3 radiance = aerialTerrain(surface,d,far.t,origin.y+float(originFrame.y),fade);
        return glaze(glass,origin,d,radiance);
    }
    source = vec3(.08,.22,.95);
    distanceToHit = -1.;
    // Negative width requests incident sky without the separately
    // integrated solar or lunar lobe on an opaque surface.
    vec3 sky=sigma<0. ? environment(d).rgb : reflectedSky(d,sigma);
    return glaze(glass,origin,d,sky*open);
}
