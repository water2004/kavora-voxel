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

bool columnWater(TerrainHit hit) {
#ifndef SKY_BACKGROUND
    if (inEnd) return !hit.lower && columnKind(hit.data)==3;
#endif
    return hit.lower ? int(hit.data.x)<0 : columnKind(hit.data)==3;
}

vec3 terrainAlbedo(TerrainHit hit, vec3 p, vec3 ray, out Lab lab) {
    lab=unpainted(hit.n);
    float y = p.y+float(originFrame.y);
    float depth = columnTop(hit.data)-y;
#ifndef SKY_BACKGROUND
    if (!inEnd)
#endif
    if (!hit.lower && columnKind(hit.data)==4 && abs(bitfieldExtract(int(hit.data.x),0,16))%9!=0
            && (hit.n.y>.5 || y>floor(columnTop(hit.data)))) {
        vec3 snow = unpackUnorm4x8(palette[0].boxes[0].x).rgb;
        return snow*snow;
    }
    bool cliff = columnDrop(hit.data)==0. && depth>1.;
    bool floorLayer = hit.lower || cliff;
    vec3 base = unpackTerrain(floorLayer ? hit.data.y>>16 : hit.data.y);
    uint id = floorLayer ? hit.materials>>16 : hit.materials&65535u;
    if (id==0u) return base*base;
    // Tint was measured on the upward-facing sprite. Preserve it for
    // the grass overlay, with the original untinted dirt showing through.
    float grey = float(palette[id].info.x>>24)/255.;
    vec3 tint = clamp(base/max(.04,grey),vec3(0.),vec3(1.));
    float pitch = 2.*length(inverseVP[1].xyz)/float(screen.y);
    float span = length(p-eye)*pitch*inversesqrt(max(.06,abs(dot(hit.n,ray))));
    vec3 uv = fract(p-hit.n*.0005);
    int face = faceIndex(hit.n);
    if (cliff && depth<2. && (palette[hit.materials&65535u].info.z&(1u<<27u))!=0u) {
        // The blocks below a grass top can change before the sampled
        // subsoil. Use the dirt face of the cap for the intervening metre.
        id = hit.materials&65535u;
        uv = face<4 ? uv.xzy : uv.zxy;
        face = 0;
    }
    vec4 texel = blockFace(id,face,uv,span,tint);
    lab=faceLab(id,face,uv,hit.n,ray,span);
    float coverage = smoothstep(.04,.6,texel.a);
    // At grazing angles most canopy footprints include alpha holes.
    // Preserve the mean colour measured on covered texels.
    if (!hit.lower && columnKind(hit.data)==4) coverage *= .48*smoothstep(.32,.8,texel.a);
    vec3 color = mix(base,texel.rgb,coverage);
    return color*color;
}

vec3 terrainEmitter(uint materials,vec3 base) {
    uint id = materials&65535u;
    if (id==0u) return base;
    float level = float(palette[id].info.z>>28)/15.;
    return unpackUnorm4x8(palette[id].info.x).rgb*(level*lampGain(level));
}

// Two by two chunks always cover a radius of eight metres. Empty groups
// reject the entire query with two words from the small header. The tag
// and height still have to match before any old toroidal slot is used.
uint lightRow(int chunkZ) {
    int row = (chunkZ&63)>>1;
    return terrain.lightRows[row>>1][row&1];
}

vec3 distantLights(vec3 p,vec3 n) {
    ivec2 start = (ivec2(floor(p.xz))+originFrame.xz-8)>>4;
    uint cols = (1u<<((start.x&63)>>1)) | (1u<<(((start.x+1)&63)>>1));
    if (((lightRow(start.y)|lightRow(start.y+1))&cols)==0u) return vec3(0.);
    float y = p.y+float(originFrame.y);
    vec3 sum = vec3(0.);
    for (int i=0;i<4;i++) {
        ivec2 chunk = start+ivec2(i&1,i>>1);
        int at = fineSlot(chunk);
        if (at<0) continue;
        uint mask = terrain.pages[at+1].y>>16;
        while (mask!=0u) {
            int k = findLSB(mask);
            mask &= mask-1u;
            ivec2 tile = ivec2(4*(k&3),k&12);
            vec2 offset = vec2(chunk*16+tile-originFrame.xz)-p.xz;
            vec2 dist = max(vec2(0.),abs(offset+2.)-1.5);
            if (dot(dist,dist)>=64.) continue;
            for (int j=0;j<16;j++) {
                ivec2 d = ivec2(j&3,j>>2);
                int index = tile.x+d.x+16*(tile.y+d.y);
                uvec2 c = terrain.pages[at+FULL_HEADER+index];
                if (columnKind(c)!=7) continue;
                float top = columnTop(c);
                float floorY = ((c.x>>19)&15u)==15u && columnDrop(c)<255. ?
                    columnGround(c) : columnBase(c);
                vec3 delta = vec3(offset+vec2(d)+.5,clamp(y,floorY,top)-y).xzy;
                float r2 = dot(delta,delta);
                if (r2>=64.) continue;
                float inv = inversesqrt(.75+r2);
                float cosine = .53+.47*max(0.,(dot(n,delta)+.5)*inv);
                // Reject light crossing solid walls. Use the midpoint
                // of the finite segment, omitting the emitting column.
                if (r2>2.) {
                    ivec2 middle = ivec2(floor(p.xz+.5*delta.xz))+originFrame.xz;
                    int other = fineSlot(middle>>4);
                    if (other>=0) {
                        uvec2 wall = terrain.pages[other+FULL_HEADER+(middle.x&15)+16*(middle.y&15)];
                        float middleY = y+.5*delta.y;
                        float drop = columnDrop(wall);
                        bool solid = columnKind(wall)>1 && columnKind(wall)!=7
                                && blockerTop(wall)>middleY+.03
                                && (columnBase(wall)<middleY || drop==0.
                                    || (drop<255. && columnGround(wall)>middleY));
                        if (solid) cosine *= columnKind(wall)==4 ? .56 : .16;
                    }
                }
                float span = min(max(1.,top-floorY),2.25/inv);
                float w = (1.-r2/64.)*inv;
                vec3 flux = terrainEmitter(terrain.pages[at+FULL_MATERIALS+(index>>1)][index&1],unpackTerrain(c.y));
                sum += (w*w*span)*cosine*flux;
            }
        }
    }
    float peak = max(sum.r,max(sum.g,sum.b));
    // Saturate dense cascades, including their hidden interior columns.
    return .68*sum/(1.+.37*peak);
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
        ColumnPage page = pageAtLevel(col>>4,0);
        if (page.base<0 || page.ceiling<=y) continue;
        uvec2 c = columnAt(page,col);
        float h = blockerTop(c)-y;
        if (h<=0.) continue;
        if (columnDrop(c)>.0 && columnBase(c)>y+1.5)
            h = columnDrop(c)>=255. ? 0. : max(0.,columnGround(c)-y);
#ifndef SKY_BACKGROUND
        if (inEnd && islandSpans(c).w>y+1.5) continue;
#endif
        float edge = .5+dot(.5-f,vec2(d));
        float w = h/(h+.23+2.1*edge);
        occlusion += w*(top ? .36 : .32+.23*cosine);
    }
    return max(.42,1.-occlusion);
}

// One shallow-water model for persistent terrain and for a bottom
// beyond the screen and the local volume. It includes both water paths.
vec3 columnBody(uvec2 data,bool lower,vec3 ray,vec3 L,vec3 ambient,vec3 sun,out float path) {
    float depth = lower ? 32. : max(.5,columnTop(data)-columnGround(data));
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
    float shadow = cosine>0. ? ridgeLight(p+.026*n,light,0.) : 0.;
    vec3 sun = directLight()*shadow;
    if (columnWater(hit)) {
        float path;
        vec3 body = columnBody(hit.data,false,ray,light,ambient,sun,path);
        return mix(body,environment(reflect(ray,n)).rgb,waterFresnel(saturate(dot(-ray,n))));
    }
    Lab lab;
    vec3 albedo = terrainAlbedo(hit,p,ray,lab);
    vec4 span = islandSpans(hit.data);
    if (hit.lower && span.y>span.z) ambient *= .78;
    if (hit.lod==0) ambient *= columnAmbient(p,n);
    if (lab.maps!=0u) {
        ambient*=lab.ao;
        cosine=max(0.,dot(lab.normal,light));
        if (hasSpec(lab)) return distantFinish(lab,albedo,n,ray,light,ambient,sun,1.);
    }
    vec3 lit = albedo*(ambient+sun*cosine+.00038);
    uint material = hit.lower ? hit.materials>>16 : hit.materials&32767u;
    if (!hit.lower && columnKind(hit.data)==7)
        lit += (vec3(.22)+3.*albedo)*terrainEmitter(material,sqrt(albedo));
    if (material!=0u && veinType(material,n)==3u) lit += veins(sqrt(albedo),true);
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
    int type = hit.lower ? 2 : columnKind(hit.data);
    bool leaves = type==4;
    bool water = columnWater(hit);
    float cosine = max(dot(n,L),0.);
    if (leaves) cosine = .23+.63*abs(dot(n,L));
    vec3 light = directLight();
    float visibility = ridgeLight(p+.026*n,L,0.);
    if (L.y>.04 && visibility>0.) visibility *= cloudLight(positionTime.xyz+p-eye,L,secondsNow,weather);
    vec3 sun = light*visibility;
    float thickness = 1.+float((hit.data.x>>19)&15u);
    bool overhead = hit.lower && columnDrop(hit.data)>thickness;
    float open = overhead ? .60 : leaves ? .71 : 1.;
    vec3 ambient = airDiffuse()*(.59+.33*n.y)*open;
    if (water) {
        float path;
        return columnBody(hit.data,hit.lower,ray,L,ambient,sun,path);
    }
    if (hit.lod==0 && !leaves) ambient *= columnAmbient(p,n);
    if (hit.lod==0 && type!=7) ambient += distantLights(p,n);
    Lab lab;
    vec3 pigment = terrainAlbedo(hit,p,ray,lab);
    if (lab.maps!=0u) {
        ambient*=lab.ao;
        cosine=max(0.,dot(lab.normal,L));
        if (hasSpec(lab)) return distantFinish(lab,pigment,n,ray,L,ambient,sun,open);
    }
    uint id = hit.materials&65535u;
    if (type==7 && (palette[id].info.z&(1u<<26u))!=0u) return molten(pigment);
    vec3 lit = pigment*(ambient+sun*cosine*open+.0035);
    if (type==7) lit += (vec3(.22)+3.*pigment)*terrainEmitter(hit.materials,sqrt(pigment));
    return lit;
}

// Continue the low-altitude part of the 124 m froxel integration over
// long distances. Integrate a falling density profile along a linear ray.
vec3 aerialTerrain(vec3 Lout, vec3 ray, float meters, float fromHeight) {
#ifndef SKY_BACKGROUND
    if (inEnd && meters>508.) {
        float h = fromHeight+.5*(meters+508.)*ray.y;
        float density = .00034+.00082*exp(-.020*abs(h-53.));
        float tau = (meters-508.)*density;
        vec3 sky = max(vec3(0.),airDiffuse()+.45*(endGradient()*ray));
        float mu = min(1.,dot(ray,solar));
        vec3 beam = directLight()*vec3(.47,.45,.84)*(.17*pow(1.2025-.9*mu,-1.5)
                  +.014*pow(1.6561-1.62*mu,-1.5));
        return mix(.91*(sky+beam),Lout,exp(-tau));
    }
#endif
    if (!terrestrial) return Lout;
    vec3 a = airPerspective(Lout,ray,meters);
    if (meters<=124.) return a;
    float d = meters-124.;
    float h0 = max(0.,fromHeight+124.*ray.y-64.);
    float h1 = max(0.,fromHeight+meters*ray.y-64.);
    float dh = abs(h0-h1)/132.;
    float mass = d*exp(-min(h0,h1)/132.)*(dh<.01 ? 1.-dh*.5 : (1.-exp(-dh))/dh);
    float dawn = smoothstep(-.13,.03,solar.y)*(1.-smoothstep(.17,.56,solar.y));
    float transmission = exp(-mass*(.00072+.0035*weather+.00065*dawn));
    vec3 source = skyAir(ray,solar,weather);
    return mix(source,a,transmission);
}

vec3 boundaryLight(vec3 ray) {
    if (!terrestrial) return environment(ray).rgb;
    if (ray.y>=.001) return reflectedSky(ray,.0005);
    return skyAir(ray,solar,weather);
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

float terrainFade(vec3 p, vec3 ray, float meters) {
    float horizontal = length(ray.xz);
    vec2 heading = ray.xz/max(horizontal,.0001);
    float valid = knownBeyond(p.xz,heading);
    float fade = (1.-valid)*smoothstep(.1,.6,horizontal);
    return max(fade,smoothstep(1550.,1920.,meters*horizontal));
}

// Both the observed water itself and the local water surface query the
// same landscape. Apply atmosphere to the reflected segment only.
vec3 terrainReflection(vec3 origin,vec3 d,float start,float open,float sigma,
                       out float distanceToHit,out vec3 source) {
    TerrainHit far = distantRay(origin,d,start,1920.,192);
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
        vec3 radiance = aerialTerrain(surface,d,far.t,origin.y+float(originFrame.y));
        float fade = terrainFade(p,d,far.t);
        return fade>.001 ? mix(radiance,boundaryLight(d),fade) : radiance;
    }
    source = vec3(.08,.22,.95);
    distanceToHit = -1.;
    // Negative width requests incident sky without the separately
    // integrated solar or lunar lobe on an opaque surface.
    if (sigma<0.) return environment(d).rgb*open;
    return reflectedSky(d,sigma)*open;
}
