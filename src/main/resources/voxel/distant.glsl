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
vec3 distantSurface(TerrainHit hit, vec3 p, vec3 ray) {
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
    float open = hit.lower ? .52 : leaves ? .80 : 1.;
    vec3 ambient = airDiffuse()*(.59+.33*n.y)*open;
    vec3 pigment = terrainAlbedo(hit,p);
    if (water) {
        // A secondary water hit ends with a filtered environment. No
        // recursive reflection or camera-path mist enters the response.
        float mu = saturate(dot(n,-ray));
        float f = .0204+.9796*pow(1.-mu,5.);
        vec3 d = reflect(ray,n);
        vec3 reflected = reflectedSky(d,.022+.022*weather);
        vec3 body = (ambient+.5*sun*L.y)*vec3(.008,.047,.040);
        if (!hit.lower && columnDrop(hit.data)<32.) {
            vec3 bottom = unpackTerrain(hit.data.y>>16);
            vec3 tint = exp(-vec3(.568,.1173,.1298)*1.65*max(1.,columnDrop(hit.data)));
            body += tint*bottom*bottom*(ambient+sun*L.y);
        }
        return mix(body,reflected,f);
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
