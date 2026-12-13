#include "ridge.glsl"
#include "atlas.glsl"

vec3 unpackTerrain(uint color) {
    return vec3((color>>11)&31u,(color>>5)&63u,color&31u) / vec3(31.,63.,31.);
}

bool columnWater(TerrainHit hit) {
    return hit.lower ? int(hit.data.x)<0 : columnKind(hit.data)==3;
}

vec3 terrainAlbedo(TerrainHit hit, vec3 p, vec3 ray) {
    float y = p.y+float(originFrame.y);
    float depth = columnTop(hit.data)-y;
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
    float lod = clamp(log2(max(1.,16.*span)),0.,4.);
    vec3 uv = fract(p-hit.n*.0005);
    int face = faceIndex(hit.n);
    if (cliff && depth<2. && (palette[hit.materials&65535u].info.z&(1u<<27u))!=0u) {
        // The blocks below a grass top can change before the sampled
        // subsoil. Use the dirt face of the cap for the intervening metre.
        id = hit.materials&65535u;
        uv = face<4 ? uv.xzy : uv.zxy;
        face = 0;
    }
    vec4 texel = blockFace(id,face,uv,lod,tint);
    float coverage = smoothstep(.04,.6,texel.a);
    // At grazing angles most canopy footprints include alpha holes.
    // Preserve the mean colour measured on covered texels.
    if (!hit.lower && columnKind(hit.data)==4) coverage *= .48*smoothstep(.32,.8,texel.a);
    vec3 color = mix(base,texel.rgb,coverage);
    return color*color;
}

vec3 terrainEmitter(uint materials,vec3 base) {
    uint id = materials&65535u;
    return id==0u ? base : unpackUnorm4x8(palette[id].info.x).rgb;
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
        ColumnPage page = pageAt(col>>4);
        if (page.base<0 || page.ceiling<=y) continue;
        uvec2 c = columnAt(page,col);
        float h = blockerTop(c)-y;
        if (h<=0.) continue;
        if (columnDrop(c)>.0 && columnBase(c)>y+1.5)
            h = columnDrop(c)>=255. ? 0. : max(0.,columnGround(c)-y);
        float edge = .5+dot(.5-f,vec2(d));
        float w = h/(h+.23+2.1*edge);
        occlusion += w*(top ? .36 : .32+.23*cosine);
    }
    return max(.42,1.-occlusion);
}

// Shared lighting for a camera hit or an off-screen reflection. Return
// surface radiance only. The caller knows the length and direction of air.
vec3 terrainDiffuse(TerrainHit hit, vec3 p, vec3 ray) {
    vec3 L = solar.y<0. ? -solar : solar;
    vec3 n = hit.n;
    int type = hit.lower ? 2 : columnKind(hit.data);
    bool leaves = type==4;
    bool water = columnWater(hit);
    float cosine = max(dot(n,L),0.);
    if (leaves) cosine = .23+.63*abs(dot(n,L));
    vec3 light = solar.y<0. ? moonColor() : sunColor(solar,weather);
    float visibility = ridgeLight(p+.026*n,L,0.);
    if (L.y>.04 && visibility>0.) visibility *= cloudLight(positionTime.xyz+p-eye,L,secondsNow,weather);
    vec3 sun = light*visibility;
    float thickness = 1.+float((hit.data.x>>19)&15u);
    bool overhead = hit.lower && columnDrop(hit.data)>thickness;
    float open = overhead ? .60 : leaves ? .71 : 1.;
    vec3 ambient = airDiffuse()*(.59+.33*n.y)*open;
    if (water) {
        float depth = hit.lower ? 32. : max(.5,columnDrop(hit.data)-1./9.);
        float path = min(32.,depth*inversesqrt(1.-WATER_ETA*WATER_ETA*(1.-ray.y*ray.y)));
        vec3 trans = exp(-WATER_EXTINCTION*path);
        vec3 incident = exp(-WATER_EXTINCTION*(depth*1.24));
        vec3 scatter = (ambient+.5*sun*L.y)*vec3(.004,.02,.018);
        vec3 bottom = unpackTerrain(hit.data.y>>16);
        vec3 body = mix(scatter,incident*bottom*bottom*(ambient+sun*L.y),trans);
        return body;
    }
    if (hit.lod==0 && !leaves) ambient *= columnAmbient(p,n);
    vec3 pigment = terrainAlbedo(hit,p,ray);
    vec3 lit = pigment*(ambient+sun*cosine*open+.0035);
    if (type==7) lit += (vec3(.22)+3.*pigment)*terrainEmitter(hit.materials,sqrt(pigment));
    return lit;
}

// Continue the low-altitude part of the 124 m froxel integration over
// long distances. Integrate a falling density profile along a linear ray.
vec3 aerialTerrain(vec3 Lout, vec3 ray, float meters, float fromHeight) {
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
    return reflectedSky(d,sigma)*open;
}
