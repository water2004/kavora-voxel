// Incoming diffuse transfer at air-cell centers, anchored to the world block grid.
// One average RGB and three signed first moments. Indices never wrap across the field.
layout(std430,binding=13) buffer LightGrid { uvec4 field[]; };
const ivec3 gridSize = ivec3(64,40,64);
ivec3 gridBase() { return ivec3(floor(eye))-gridSize/2; }
int gridIndex(ivec3 q) { return q.x + 64*(q.z + 64*q.y); }
vec3 irradianceAt(ivec3 local, vec3 n) {
    ivec3 q = local-gridBase();
    if (any(greaterThanEqual(uvec3(q),uvec3(gridSize)))) return vec3(0.);
    uvec4 v = field[gridIndex(q)];
    vec3 mean = unpackUnorm4x8(v.x).rgb;
    mat3 first = mat3(unpackSnorm4x8(v.y).rgb,unpackSnorm4x8(v.z).rgb,unpackSnorm4x8(v.w).rgb);
    vec3 edge = min(vec3(q),vec3(gridSize-1-q));
    float fade = smoothstep(0.,6.,min(edge.x,min(edge.y,edge.z)));
    return fade*max(vec3(0.),mean+.85*first*n);
}

// Match VoxelWorld's toroidal 16³ sections. Clip before wrapping, including negative coordinates.
const ivec3 extent = ivec3(128,64,128);
uvec2 voxel(ivec3 local) {
    if (any(greaterThanEqual(uvec3(local), uvec3(extent)))) return uvec2(0);
    ivec3 p = (local + originFrame.xyz) & (extent-1);
    int page = (p.x>>4) | ((p.z>>4)<<3) | ((p.y>>4)<<6);
    return cells[(page<<12) | (p.x&15) | ((p.z&15)<<4) | ((p.y&15)<<8)];
}
uvec2 atPoint(vec3 p) { return voxel(ivec3(floor(p))); }
uint kind(uvec2 v) { return v.x >> 24; }
vec3 pigment(uvec2 v) { return unpackUnorm4x8(v.x).rgb; }
vec3 localFlux(uvec2 v) { return unpackUnorm4x8(v.y).rgb; }
float skyAccess(uvec2 v) { return float(v.y >> 28) / 15.0; }
float emission(uvec2 v) { return float((v.y >> 24) & 15u) / 15.0; }
float coverage(vec3 p) {
    vec3 e = min(p,vec3(extent)-p);
    return smoothstep(0.,9.,min(e.x,min(e.y,e.z)));
}
float daylight() { return smoothstep(-.14,.2,solar.y); }
vec3 diffuseSky() {
    vec3 day = mix(vec3(.34,.215,.18),vec3(.235,.323,.475),smoothstep(0.,.48,solar.y));
    return mix(vec3(.017,.032,.067),day,daylight()) * (1.-.38*weather);
}

struct Hit {
    uvec2 data;
    vec3 trans;
    vec3 normal;
    float t;
};

bool subcell(uint mask, vec3 f) {
    ivec3 h = ivec3(greaterThanEqual(f,vec3(.5)));
    return (mask & (1u << (h.x + 2*h.z + 4*h.y))) != 0u;
}

// DDA in local coordinates. Partial cells retain their three internal half-plane crossings.
bool shapeHit(uint mask, vec3 o, vec3 d, vec3 inv, float enter, float leave) {
    if (subcell(mask, o+d*(enter+.0001))) return true;
    vec3 cuts = (.5-o)*inv;
    for (int i=0;i<3;i++)
        if (cuts[i]>enter && cuts[i]<leave && subcell(mask,o+d*(cuts[i]+.0001))) return true;
    return false;
}

Hit trace(vec3 origin, vec3 d, int limit, bool visibility) {
    Hit h = Hit(uvec2(0),vec3(1.),vec3(0.,1.,0.),0.);
    ivec3 p = ivec3(floor(origin));
    ivec3 s = mix(ivec3(-1),ivec3(1),greaterThanEqual(d,vec3(0.)));
    vec3 inv = vec3(s)/max(abs(d),vec3(1e-6));
    vec3 tMax = (vec3(p) + max(vec3(s), vec3(0.)) - origin)*inv;
    for (int i=0;i<limit;i++) {
        uvec2 v = voxel(p);
        uint k = kind(v);
        if (k == 0u) break;
        float t = min(tMax.x,min(tMax.y,tMax.z));
        if (k == 2u || (k >= 8u && shapeHit(k,origin-vec3(p),d,inv,h.t,t)) ||
                (!visibility && (k == 4u || emission(v) > .15))) {
            h.data = v;
            return h;
        }
        if (k == 4u) h.trans *= vec3(.46,.58,.33);
        if (k == 5u) h.trans *= mix(vec3(.08),vec3(.98),pigment(v));
        if (k == 6u) h.trans *= .57;
        if (k == 3u) h.trans *= vec3(.78,.93,.945);
        vec3 axis = vec3(lessThanEqual(tMax,vec3(t)));
        h.normal = -axis*vec3(s);
        p += ivec3(axis)*s;
        tMax += axis*abs(inv);
        h.t = t;
    }
    return h;
}

vec3 visibilityAt(vec3 p, vec3 d, int steps) {
    Hit h = trace(p,d,steps,true);
    return kind(h.data)==0u ? h.trans : vec3(0.);
}

// Evaluate a secondary hit without screen color, view fog, or any recursive specular term.
vec3 secondary(Hit hit, vec3 p, vec3 dir) {
    vec3 albedo = pigment(hit.data);
    vec3 q = p + dir*hit.t + .03*hit.normal;
    uvec2 outside = atPoint(q);
    float open = skyAccess(outside);
    float lit = max(dot(hit.normal,solar),0.)*smoothstep(.6,1.,open);
    vec3 incident = (.25+.55*max(hit.normal.y,0.))*diffuseSky()*open
        + sunColor(solar,weather)*lit + localFlux(outside)*1.6;
    return hit.trans*(albedo*albedo*incident + 2.8*albedo*emission(hit.data));
}
