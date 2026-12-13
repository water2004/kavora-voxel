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
uint slot(uvec2 v) { return v.x & 32767u; }
vec3 pigment(uvec2 v) { return unpackUnorm4x8(palette[slot(v)].info.x).rgb; }
vec3 averageBase(uvec2 v) { return unpackUnorm4x8(palette[slot(v)].info.w).rgb; }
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

// Direction.get3DDataValue: down, up, north, south, west, east. Reflect the
// dominant quad's orientation and keep bilinear filtering inside its sprite.
vec4 surfaceTexel(uvec2 v, vec3 local, vec3 normal, float lod) {
    uint id = slot(v);
    if (id==0u) return vec4(.5,.5,.5,1.);
    int face = abs(normal.y)>.5 ? int(normal.y>0.) :
        abs(normal.z)>.5 ? 2+int(normal.z>0.) : 4+int(normal.x>0.);
    uvec4 pair = palette[id].uv[face>>1];
    uvec2 packed = (face&1)==0 ? pair.xy : pair.zw;
    vec2 lo = unpackUnorm2x16(packed.x);
    vec2 hi = unpackUnorm2x16(packed.y);
    vec2 f = face<2 ? local.xz : face<4 ? local.xy : local.zy;
    uint flags = palette[id].info.z >> (4+face*3);
    if ((flags&1u)!=0u) f=f.yx;
    if ((flags&2u)!=0u) f.x = 1.-f.x;
    if ((flags&4u)!=0u) f.y = 1.-f.y;
    vec2 margin = min((hi-lo)*.5,vec2(.51*exp2(ceil(lod)))/textureSize(blockAtlas,0));
    vec4 rgba = textureLod(blockAtlas,clamp(mix(lo,hi,f),lo+margin,hi-margin),lod);
    uint tint = palette[id].info.y;
    if (((tint>>(24+face))&1u)!=0u) rgba.rgb *= unpackUnorm4x8(tint).rgb;
    return rgba;
}

// Intersect the cached outline inside the DDA interval, including internal
// stair risers. A bounding box never blocks the whole cell by construction.
bool shapeHit(uvec2 v, vec3 o, vec3 inv, float end, inout Hit h) {
    uint id = slot(v);
    uint count = palette[id].info.z & 15u;
    if (count==0u) return kind(v)!=7u || emission(v)>.1;
    float nearest = end+.0001;
    vec3 normal = h.normal;
    for (uint i=0u; i<count; ++i) {
        uint box = palette[id].boxes[i>>2u][i&3u];
        vec3 lo = vec3((uvec3(box)>>uvec3(0,5,10))&31u)/16.;
        vec3 hi = vec3((uvec3(box)>>uvec3(15,20,25))&31u)/16.;
        vec3 a = (lo-o)*inv, b = (hi-o)*inv;
        vec3 entry = min(a,b), exitT = max(a,b);
        float near = max(entry.x,max(entry.y,entry.z));
        float far = min(exitT.x,min(exitT.y,exitT.z));
        if (near>=nearest || far<=max(h.t,near)+.00001) continue;
        nearest = max(h.t,near);
        vec3 axis = near==entry.x ? vec3(1.,0.,0.) : near==entry.y ? vec3(0.,1.,0.) : vec3(0.,0.,1.);
        normal = -sign(inv)*axis;
    }
    if (nearest>end) return false;
    h.t = nearest;
    h.normal = normal;
    return true;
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
        bool stop = k == 2u;
        if (k == 4u) {
            float alpha = surfaceTexel(v,origin+d*h.t-vec3(p),h.normal,0.).a;
            stop = !visibility && alpha>.48;
            h.trans *= mix(vec3(1.),vec3(.26,.43,.16),visibility ? alpha : 0.);
        }
        if (k>=5u && (k!=7u || emission(v)>.1)) {
            if (shapeHit(v,origin-vec3(p),inv,t,h)) {
                if (k == 5u) h.trans *= mix(vec3(.08),vec3(.98),pigment(v));
                else stop = k!=7u || !visibility;
            }
        }
        if (stop) {
            h.data = v;
            return h;
        }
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
    vec3 point = p + dir*hit.t;
    float lod = clamp(log2(max(1.,length(point-eye)*32./float(screen.y))),0.,3.);
    vec4 texel = surfaceTexel(hit.data,fract(point-.001*hit.normal),hit.normal,lod);
    vec3 albedo = mix(averageBase(hit.data),texel.rgb,smoothstep(.08,.6,texel.a));
    vec3 q = point+.025*hit.normal;
    uvec2 outside = atPoint(q);
    float open = skyAccess(outside);
    float lit = max(dot(hit.normal,solar),0.)*smoothstep(.6,1.,open);
    vec3 sky = diffuseSky()*(.59+.33*hit.normal.y)*open*open;
    vec3 incident = sky + sunColor(solar,weather)*lit + localFlux(outside)*2.2
        + irradianceAt(ivec3(floor(q)),hit.normal)*1.85;
    vec3 glow = pigment(hit.data)*emission(hit.data);
    return hit.trans*(albedo*albedo*(incident+glow*3.)+.22*glow);
}
