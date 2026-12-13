#include "ridge.glsl"

vec3 unpackTerrain(uint color) {
    return vec3((color>>11)&31u,(color>>5)&63u,color&31u) / vec3(31.,63.,31.);
}

bool columnWater(TerrainHit hit) {
    return hit.lower ? int(hit.data.x)<0 : columnKind(hit.data)==3;
}

vec3 terrainAlbedo(TerrainHit hit, vec3 p) {
    float y = p.y+float(originFrame.y);
    bool floorLayer = hit.lower || (columnDrop(hit.data)==0. && y<columnTop(hit.data)-1.1);
    vec3 base = unpackTerrain(floorLayer ? hit.data.y>>16 : hit.data.y);
    return base*base;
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
    float open = overhead ? .58 : leaves ? .69 : 1.;
    vec3 ambient = airDiffuse()*(.59+.33*n.y)*open;
    vec3 pigment = terrainAlbedo(hit,p);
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
    vec3 lit = pigment*(ambient+sun*cosine*open+.0035);
    if (type==7) lit += (vec3(.22)+3.*pigment)*sqrt(pigment);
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

// Keep terrain visible through the raster cutoff where the player has
// observed more chunks. Near an unknown edge, retain the atmospheric fade.
float knownBeyond(vec2 localXZ,vec2 dir) {
    if (terrain.ring.z==0) return 0.;
    ivec2 cx = (ivec2(floor(localXZ+dir*19.))+originFrame.xz)>>4;
    if (pageAt(cx).base<0) return 0.;
    cx = (ivec2(floor(localXZ+dir*47.))+originFrame.xz)>>4;
    return pageAt(cx).base<0 ? .46 : 1.;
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
        return mix(radiance,skyAir(d,solar,weather),terrainFade(p,d,far.t));
    }
    source = vec3(.08,.22,.95);
    distanceToHit = -1.;
    return reflectedSky(d,sigma)*open;
}
