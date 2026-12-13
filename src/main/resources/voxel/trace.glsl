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
vec3 diffuseSky() { return airDiffuse(); }

#include "field.glsl"

struct Hit {
    uvec2 data;
    vec3 trans;
    vec3 normal;
    float t;
    float wet; // metres in water, independent of the number of cell faces crossed
};

// RGB absorption over one block plus the independently specified
// medium extinction (linearized sRGB 0.60, 0.90, 0.89 over 20 metres).
const vec3 WATER_EXTINCTION = vec3(.568,.1173,.1298);
vec3 transmission(Hit h) {
    return h.wet>0. ? h.trans*exp(-WATER_EXTINCTION*h.wet) : h.trans;
}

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

// Brick addresses use the same XZY page swizzle as the full-resolution
// cells. An unloaded brick is never classified as empty.
int flatLayers(ivec3 p) {
    ivec3 a = (p+originFrame.xyz)&(extent-1);
    int page = (a.x>>4) | ((a.z>>4)<<3) | ((a.y>>4)<<6);
    int brick = (page<<6) | ((a.x>>2)&3) | (a.z&12) | ((a.y&12)<<2);
    return bricks[brick];
}

Hit traceTo(vec3 origin, vec3 d, int limit, bool visibility, ivec3 target) {
    Hit h = Hit(uvec2(0),vec3(1.),vec3(0.,1.,0.),0.,0.);
    ivec3 p = ivec3(floor(origin));
    ivec3 s = mix(ivec3(-1),ivec3(1),greaterThanEqual(d,vec3(0.)));
    vec3 inv = vec3(s)/max(abs(d),vec3(1e-20));
    ivec3 edge = max(s,ivec3(0));
    for (int i=0;i<limit*2+3;i++) {
        if (h.t>=float(limit)) break;
        precise vec3 tMax = (vec3(p+edge)-origin)*inv;
        if (target.x>=0 && all(equal(p,target))) break;
        if (limit>=20 && target.x<0) {
            if (any(greaterThanEqual(uvec3(p),uvec3(extent)))) break;
            int layers = flatLayers(p);
            if (layers>=0) {
                ivec3 brick = p & ~3;
                precise vec3 exitAt = (vec3(brick+4*edge)-origin)*inv;
                float t = min(exitAt.x,min(exitAt.y,exitAt.z));
                if (layers>0) {
                    float end = min(float(limit),t);
                    float plane = float(brick.y+layers);
                    float crossT = clamp((plane-origin.y)*inv.y,h.t,end);
                    h.wet += d.y>=0. ? crossT-h.t : end-crossT;
                }
                // The integer floor is at most one cell away at a grazing
                // boundary. Resolve it with the fine DDA's plane equation.
                ivec3 q = clamp(ivec3(floor(origin+t*d)),brick,brick+3);
                precise vec3 nearT = (vec3(q+1-edge)-origin)*inv;
                precise vec3 farT = (vec3(q+edge)-origin)*inv;
                ivec3 back = ivec3(greaterThan(nearT,vec3(t)));
                ivec3 forward = ivec3(lessThanEqual(farT,vec3(t)));
                p = q + (forward-back)*s;
                h.t = t;
                precise vec3 crossed = (vec3(p+1-edge)-origin)*inv;
                h.normal = -vec3(s)*vec3(equal(crossed,vec3(t)));
                continue;
            }
        }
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
            if (shapeHit(v,origin-vec3(p),inv,min(float(limit),t),h)) {
                if (k == 5u) h.trans *= mix(vec3(.08),vec3(.98),pigment(v));
                else stop = k!=7u || !visibility;
            }
        }
        if (stop) {
            h.data = v;
            return h;
        }
        if (k == 3u) h.wet += min(float(limit),t)-h.t;
        vec3 axis = vec3(lessThanEqual(tMax,vec3(t)));
        h.normal = -axis*vec3(s);
        p += ivec3(axis)*s;
        h.t = t;
    }
    return h;
}

Hit trace(vec3 origin,vec3 d,int limit,bool visibility) {
    return traceTo(origin,d,limit,visibility,ivec3(-1));
}

vec3 visibilityAt(vec3 p, vec3 d, int meters) {
    Hit h = trace(p,d,meters,true);
    return kind(h.data)==0u ? transmission(h) : vec3(0.);
}
