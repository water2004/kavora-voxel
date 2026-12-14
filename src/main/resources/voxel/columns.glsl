// DistantWindow. Coordinates in the SSBO are absolute integers. Carry
// ray origins relative to the local voxel volume to preserve precision.
layout(std430,binding=46) readonly buffer Distant {
    ivec4 ring;   // centre chunk XZ, generation, highest possible surface
    ivec4 known;  // minimum and exclusive maximum observed chunks
    ivec4 sectors[256]; // region XZ, signed ceiling + focus slot, 4x4 groups of four chunks
    uvec2 lightRows[16]; // 32x32 groups in the 1 m ring
    uvec2 padding[12];
    uvec2 pages[];
} terrain;

struct ColumnPage {
    int base;
    int lod;
    float ceiling;
};
struct TerrainHit {
    float t;
    vec3 n;
    uvec2 data;
    int lod;
    bool lower;
    uint materials;
};

int columnKind(uvec2 data) { return int(data.x>>16)&7; }
#ifndef SKY_BACKGROUND
// End columns use the same eight bytes as the Overworld. Bound both
// intervals above and below, collapsing the second to zero when absent.
// Heights are exclusive top, base, lower exclusive top, lower base.
vec4 islandSpans(uvec2 data) {
    float top = float(data.x&255u)+1.;
    float base = float((data.x>>8)&255u);
    float length = float(data.x>>25);
    float depth = float((data.x>>19)&63u)+1.;
    return vec4(top,length>0. ? top-depth : base,base+length,base);
}

float columnTop(uvec2 data) {
    return inEnd ? islandSpans(data).x : float(bitfieldExtract(int(data.x),0,16))*(1./9.);
}
float columnDrop(uvec2 data) {
    if (inEnd) {
        vec4 h = islandSpans(data);
        return h.z>h.w ? h.x-h.z : 255.;
    }
    return float((data.x>>23)&255u);
}
float columnBase(uvec2 data) {
    if (inEnd) return islandSpans(data).y;
    return ceil(columnTop(data))-1.-float((data.x>>19)&15u);
}
float columnGround(uvec2 data) {
    if (inEnd) return islandSpans(data).z;
    return ceil(columnTop(data))-columnDrop(data)-(int(data.x)<0 ? 1./9. : 0.);
}

// Full pages can recover the original untinted mean from the palette,
// leaving the colour pair available for two more vertical air intervals.
uint endColor(uint id) {
    uint c = palette[id].info.w;
    return ((c<<8)&0xf800u) | ((c>>5)&0x07e0u) | ((c>>19)&31u);
}

vec4 airCuts(uint s) {
    return vec4((uvec4(s)>>uvec4(0,8,16,24))&255u);
}

void passGap(vec2 cut,float y0,float dy,inout float hit,inout vec3 n) {
    vec2 t = (cut-y0)/dy;
    if (hit>=min(t.x,t.y) && hit<max(t.x,t.y)) {
        hit = max(t.x,t.y);
        n = vec3(0,dy>0. ? -1. : 1.,0);
    }
}

float islandOverlap(vec3 pos) {
    float range = max(abs(pos.y),length(pos.xz));
    return smoothstep(.865,1.020,range/max(48.,deltaFar.w));
}
#else
float columnTop(uvec2 data) { return float(bitfieldExtract(int(data.x),0,16))*(1./9.); }
float columnDrop(uvec2 data) { return float((data.x>>23)&255u); }
float columnBase(uvec2 data) {
    return ceil(columnTop(data))-1.-float((data.x>>19)&15u);
}
float columnGround(uvec2 data) {
    return ceil(columnTop(data))-columnDrop(data)-(int(data.x)<0 ? 1./9. : 0.);
}
#endif

const int FULL_HEADER = 6;
const int FULL_MATERIALS = FULL_HEADER+256;
const int FULL_STRIDE = FULL_MATERIALS+128;

// Local lights don't need fallback to a reduced page. Specializing this
// path also avoids extending the lifetime of the traversal's LOD state.
int fineSlot(ivec2 c) {
    if (any(greaterThanEqual(uvec2(c-terrain.ring.xy+32),uvec2(64)))) return -1;
    int at = FULL_STRIDE*((c.x&63)+64*(c.y&63));
    if (any(notEqual(ivec2(terrain.pages[at]),c)) ||
            int(terrain.pages[at+1].x)!=terrain.ring.z) return -1;
    return at;
}

// The chunk remains addressable through the coarser page while a new
// high-resolution strip is being restored from the archive.
ColumnPage pageAtLevel(ivec2 chunk,int lod) {
    ivec2 dc = chunk-terrain.ring.xy;
    int radius = max(max(dc.x,-1-dc.x),max(dc.y,-1-dc.y));
    int first = radius<32 ? 0 : radius<64 ? 1 : radius<128 ? 2 : 3;
    const ivec3 base = ivec3(0,FULL_STRIDE*4096,FULL_STRIDE*4096+70*16384);
    const ivec3 stride = ivec3(FULL_STRIDE,70,18);
    for (int i=max(first,lod);i<3;i++) {
        int size = 64<<i;
        ivec2 slot = chunk & (size-1);
        int at = base[i]+stride[i]*(slot.x+size*slot.y);
        if (any(notEqual(ivec2(terrain.pages[at]),chunk))) continue;
        ivec2 tag = ivec2(terrain.pages[at+1]);
        if (tag.x==terrain.ring.z) return ColumnPage(at,i,float(bitfieldExtract(tag.y,0,16)));
    }
    return ColumnPage(-1,2,-32768.);
}

// Pick detail in world space at normal FOV. At narrow angles the
// requested footprint can extend beyond the full-resolution ring.
ColumnPage tilePage(ivec2 tile,int focus,float magnification) {
    vec2 d = abs(vec2(tile*4+2-originFrame.xz)-eye.xz);
    float radius = max(d.x,d.y);
    // Dither the transition with a fixed phase per 4 m world tile.
    float stagger = float((uint(tile.x)*0x3c6ef361u ^ uint(tile.y)*0x74f68cadu)&65535u)/65536.-.5;
    radius += stagger*48.;
    int lod = radius<344.*magnification ? 0 : radius<808.*magnification ? 1 : 2;
    ivec2 chunk = tile>>2;
    ColumnPage regular = pageAtLevel(chunk,lod);
    if (focus!=0 && lod==0 && regular.lod!=0) {
        // DistantWindow appends full pages after the three regular rings.
        // A partially restored region can still have the old slot's tags.
        const int base = FULL_STRIDE*4096+70*16384+18*65536;
        int at = base+FULL_STRIDE*((focus-1)*256+(chunk.y&15)*16+(chunk.x&15));
        if (all(equal(ivec2(terrain.pages[at]),chunk))) {
            ivec2 tag = ivec2(terrain.pages[at+1]);
            if (tag.x==terrain.ring.z) return ColumnPage(at,0,float(bitfieldExtract(tag.y,0,16)));
        }
    }
    return regular;
}

uvec2 columnAt(ColumnPage page,ivec2 column) {
    ivec2 p = (column&15)>>page.lod;
    int start = page.base+(page.lod<2 ? FULL_HEADER : 2);
    return terrain.pages[start+p.x+p.y*(16>>page.lod)];
}

uint columnMaterials(ColumnPage page,ivec2 column) {
    if (page.lod!=0) return 0u;
    int i = (column.x&15)+16*(column.y&15);
    return terrain.pages[page.base+FULL_MATERIALS+(i>>1)][i&1];
}

float columnCeiling(ColumnPage page,ivec2 column) {
    int i = ((column.x>>2)&3) + (column.y&12);
    uvec2 packed = terrain.pages[page.base+2+(i>>2)];
    return float(bitfieldExtract(int(packed[(i>>1)&1]),(i&1)*16,16));
}

vec2 tileExit(ivec2 col, int width, ivec2 stepMask, vec2 rayOrigin, vec2 inv) {
    ivec2 corner = (col & ~(width-1))-originFrame.xz+stepMask*width;
    precise vec2 t = (vec2(corner)-rayOrigin)*inv;
    return t;
}

// Intersect the upper interval and the unbounded floor separately.
// A gap beneath a roof or treetop stays open to nearly horizontal rays.
bool columnHit(uvec2 cell, vec3 normal, float y0, float invY, float t, float end,
               out float hit, out vec3 face, out bool lower) {
#ifndef SKY_BACKGROUND
    if (inEnd) {
        vec4 times = (islandSpans(cell)-y0)*invY;
        bool up = invY>0.;
        if (up) times = times.wzyx;
        bool second = t>=times.y || times.x==times.y;
        vec2 interval = second ? times.zw : times.xy;
        hit = max(t,interval.x);
        face = t<=interval.x ? vec3(0,up ? -1. : 1.,0) : normal;
        lower = second!=up;
        return hit<min(end,interval.y);
    }
#endif
    float top = columnTop(cell);
    float bottom = columnBase(cell);
    float drop = columnDrop(cell);
    float ground = columnGround(cell);
    int type = columnKind(cell);
    bool longFall = type==7 && ((cell.x>>19)&15u)==15u;
    if ((type==3 || longFall) && drop<255.) bottom = min(bottom,ground);
    // Parameterize vertical intersections from the original ray as well.
    // A split of a 4 m footprint into four 1 m steps must pick the same
    // normal when a surface coincides with an interior step boundary.
    vec3 times = (vec3(top,bottom,ground)-y0)*invY;
    hit = t;
    face = normal;
    lower = false;
    if (invY<0.) {
        if (t<=times.x) {
            hit = times.x;
            face = vec3(0,1,0);
        } else if (t>=times.y) {
            if (drop>=255.) return false;
            if (t<=times.z && drop!=0.) {
                hit = times.z;
                face = vec3(0,1,0);
            }
            lower = true;
        }
    } else {
        if (t>=times.x) return false;
        if (t<=times.y) {
            if (drop==0. || (drop<255. && t<times.z)) lower = true;
            else {
                hit = times.y;
                face = vec3(0,-1,0);
            }
        }
    }
    return hit<end;
}

#ifdef SKY_BACKGROUND
// A bit denotes a complete, submitted mesh in this frame, never just a
// resident or requested page. Coordinates are bounded by terrain.ring.
layout(std430,binding=84) readonly buffer SurfaceCoverage { uint drawn[2048]; uint remainder[2048]; };
float remainingHeight(ivec2 chunk) {
    int i = ((chunk.x>>2)&63)+((chunk.y&252)<<4);
    return float(bitfieldExtract(int(remainder[i>>1]),(i&1)*16,16));
}
bool hasShell(ivec2 chunk) {
    int i = (chunk.x&255)+256*(chunk.y&255);
    return (drawn[i>>5] & (1u<<(i&31)))!=0u;
}
#endif

TerrainHit traceColumns(vec3 origin, vec3 d, float first, float last, int budget, bool shells) {
    TerrainHit miss = TerrainHit(-1.,vec3(0.),uvec2(0),0,false,0u);
    float highest = float(terrain.ring.w);
    if (terrain.ring.z==0 || highest<=-32768.) return miss;
    float startY = origin.y+float(originFrame.y);
    float dy = d.y;
    if (abs(dy)<1e-7) dy = 1e-7;
    float heightLimit = (highest+.01-startY)/dy;
    if (dy>0.) last = min(last,heightLimit);
    else first = max(first,heightLimit);
#ifndef SKY_BACKGROUND
    if (inEnd) {
        float low = (float(terrain.padding[0].x)-.01-startY)/dy;
        if (dy>0.) first = max(first,low);
        else last = min(last,low);
    }
#endif
    if (last<=first) return miss;
    vec2 dir = mix(max(vec2(1e-7),d.xz),min(vec2(-1e-7),d.xz),lessThan(d.xz,vec2(0.)));
    vec2 inv = 1./dir;
    vec2 forward = sign(dir);
    ivec2 stepDir = ivec2(forward);
    ivec2 stepMask = ivec2(greaterThan(dir,vec2(0.)));
    vec2 lo = vec2(max(terrain.known.xy,terrain.ring.xy-128)*16-originFrame.xz);
    vec2 hi = vec2(min(terrain.known.zw,terrain.ring.xy+128)*16-originFrame.xz);
    vec2 a = (lo-origin.xz)*inv, b = (hi-origin.xz)*inv;
    vec2 enter = min(a,b), exitAt = max(a,b);
    float t = max(first,max(enter.x,enter.y));
    last = min(last,min(exitAt.x,exitAt.y));
    vec3 face = vec3(0.,1.,0.);
    float magnification = min(7.,viewMagnification());
    ivec2 prior = ivec2(2147483647);
    ColumnPage page = ColumnPage(-1,2,-32768.);
    for (int i=0;i<budget && t<last;i++) {
        vec2 p = origin.xz+t*dir;
        float y = startY+t*dy;
        // The reconstructed point can be one ulp on the wrong side
        // of a boundary. Classify it with the same ray parameter used
        // by tileExit, including exact ties at a corner.
        ivec2 local = ivec2(floor(p));
        precise vec2 nearT = (vec2(local+1-stepMask)-origin.xz)*inv;
        precise vec2 farT = (vec2(local+stepMask)-origin.xz)*inv;
        local += stepDir*(ivec2(lessThanEqual(farT,vec2(t)))-ivec2(greaterThan(nearT,vec2(t))));
        ivec2 col = local+originFrame.xz;
        ivec2 chunk = col>>4;
        ivec2 region = col>>8;
        ivec4 group = terrain.sectors[(region.x&15)+16*(region.y&15)];
        vec2 boundary = tileExit(col,256,stepMask,origin.xz,inv);
        float end = min(last,min(boundary.x,boundary.y));
        if (all(equal(group.xy,region)) && min(y,startY+end*dy)<=float(bitfieldExtract(group.z,0,16))) {
            int bit = ((chunk.x>>2)&3)+(chunk.y&12);
            bool skip = (group.w & (1<<bit))==0;
#ifdef SKY_BACKGROUND
            if (skip || shells) {
                boundary = tileExit(col,64,stepMask,origin.xz,inv);
                end = min(last,min(boundary.x,boundary.y));
                if (shells && min(y,startY+end*dy)>remainingHeight(chunk)) skip = true;
            }
#endif
            if (skip) {
                boundary = tileExit(col,64,stepMask,origin.xz,inv);
            } else {
                if (any(notEqual(col>>2,prior))) {
                    page = tilePage(col>>2,group.z>>16,magnification);
                    prior = col>>2;
                }
                boundary = tileExit(col,16,stepMask,origin.xz,inv);
                end = min(last,min(boundary.x,boundary.y));
                if (page.base>=0 && min(y,startY+end*dy)<=page.ceiling) {
                    boundary = tileExit(col,4,stepMask,origin.xz,inv);
                    end = min(last,min(boundary.x,boundary.y));
                    if (page.lod==2 || min(y,startY+end*dy)<=columnCeiling(page,col)) {
                        boundary = tileExit(col,1<<page.lod,stepMask,origin.xz,inv);
                        end = min(last,min(boundary.x,boundary.y));
                        uvec2 data = columnAt(page,col);
                        float hit; vec3 n; bool lower;
                        if (columnKind(data)>1 && columnHit(data,face,startY,1./dy,t,end,hit,n,lower)) {
#ifndef SKY_BACKGROUND
                            uint slots = columnMaterials(page,col);
                            if ((slots&0x80000000u)!=0u) {
                                vec4 cuts = airCuts(data.y);
                                passGap(cuts.xy,startY,dy,hit,n);
                                passGap(cuts.zw,startY,dy,hit,n);
                                slots &= 0x7fff7fffu;
                                data.y = endColor(slots&32767u) | (endColor(slots>>16)<<16);
                            }
                            if (hit<end) return TerrainHit(hit,n,data,page.lod,lower,slots);
#else
                            bool replace = shells && hasShell(chunk)
                                && startY+hit*dy>ceil(columnTop(data))-23.;
                            bool fluid = lower ? int(data.x)<0 : columnKind(data)==3;
                            uint ids = columnMaterials(page,col);
                            bool lava = columnKind(data)==7 && (palette[ids&65535u].info.z&(1u<<26u))!=0u;
                            if (!replace || fluid || lava)
                                return TerrainHit(hit,n,data,page.lod,lower,ids);
                            // A branch or roof can cover a second, wet interval.
                            if (int(data.x)<0 && dy<0.) {
                                float waterT = (columnGround(data)-startY)/dy;
                                if (waterT>=t && waterT<end)
                                    return TerrainHit(waterT,vec3(0,1,0),data,page.lod,true,ids);
                            }
#endif
                        }
                    }
                }
            }
        }
        face = boundary.x<boundary.y ? vec3(-forward.x,0,0) : vec3(0,0,-forward.y);
        t = min(boundary.x,boundary.y);
    }
    return miss;
}

TerrainHit distantRay(vec3 origin, vec3 d, float first, float last, int budget) {
    return traceColumns(origin,d,first,last,budget,false);
}
