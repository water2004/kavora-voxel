#include "outline.glsl"

// DistantWindow + TerrainPage. All addresses within a page are relative
// uint indices. Never follow a directory entry without checking its tag.
layout(std430,binding=46) readonly buffer Distant {
    ivec4 ring;
    ivec4 known;
    ivec4 sectors[256];
    ivec4 directory[65536];
    uint words[];
} terrain;
#ifdef SKY_BACKGROUND
layout(std430,binding=84) readonly buffer SurfaceCoverage { uint covered[]; };
#endif

struct TerrainHit {
    float t;
    vec3 n;
    uvec3 data; // top in ninths + kind, RGB565 + bed colour, bed Y
    int lod;
    bool overhead;
    uint materials;
};

int terrainSlot(ivec2 chunk) { return (chunk.x&255)+((chunk.y&255)<<8); }
int terrainPage(ivec2 chunk) {
    if (terrain.ring.z==0 || any(greaterThanEqual(uvec2(chunk-terrain.ring.xy+128),uvec2(256)))) return -1;
    ivec4 tag=terrain.directory[terrainSlot(chunk)];
    return all(equal(tag.xyz,ivec3(chunk,terrain.ring.z))) ? tag.w : -1;
}

// Width of the aligned region that is safe to skip if no page is
// resident. The region mask holds 4x4 groups of 4x4 chunks.
int terrainSpan(ivec2 chunk,out int base) {
    base=-1;
    ivec2 region=chunk>>4;
    ivec4 group=terrain.sectors[(region.x&15)+16*(region.y&15)];
    if (any(notEqual(group.xy,region)) || group.w==0) return 256;
    int bit=((chunk.x>>2)&3)+(chunk.y&12);
    if ((group.w&(1<<bit))==0) return 64;
    base=terrainPage(chunk);
    return 16;
}

int columnKind(uvec3 data) { return int(data.x>>16)&15; }
float columnTop(uvec3 data) { return float(bitfieldExtract(int(data.x),0,16))/9.; }
float columnGround(uvec3 data) { return float(bitfieldExtract(int(data.z),0,16)); }

// Only water optics and the directional ridge cache need a vertical projection.
uvec3 skyProjection(int base,ivec2 column) {
    if (base<0 || int(terrain.words[base+2])<=-32768) return uvec3(0);
    int lod=int(terrain.words[base+4]);
    ivec2 p=(column&15)>>lod;
    int i=base+int(terrain.words[base+7])+2*(p.x+p.y*(16>>lod));
    uint bed=terrain.words[i+1];
    return uvec3(terrain.words[i],bed&0xffff0000u,bed&65535u);
}

// A missing voxel says nothing about which medium the receiver is in.
// Only extrapolate the observed water interval, never a cave below it.
float observedWaterDepth(vec3 p) {
    if (!terrestrial || terrain.ring.z==0) return 0.;
    ivec2 col = ivec2(floor(p.xz))+originFrame.xz;
    int slotId = terrainPage(col>>4);
    if (slotId<0) return 0.;
    uvec3 data = skyProjection(slotId,col);
    float y = p.y+float(originFrame.y);
    if (columnKind(data)!=3 || y<columnGround(data)-.06) return 0.;
    return max(0.,columnTop(data)-y);
}

float islandOverlap(vec3 pos) {
    float range=max(abs(pos.y),length(pos.xz));
    return smoothstep(.865,1.020,range/max(48.,deltaFar.w));
}

struct Octant {
    int level;  // log2 of traversal width, independent of material detail
    int lod;
    int kind;
    uint paint;
    float low;
    float high;
};

// One root for each populated Minecraft section, shared between primary,
// reflection, occlusion and shadow queries. Uniform regions terminate early.
Octant octantAt(int base,ivec3 p,bool mesh) {
    Octant o=Octant(4,0,0,0u,0.,0.);
    int layer=(p.y>>4)-int(terrain.words[base]);
    if (uint(layer)>=terrain.words[base+1]) return o;
    int index=base+8+3*layer;
    int root=int(terrain.words[index]);
    if (root==0) return o;
    root+=base;
    uint detail=terrain.words[index+2];
    o.lod=int(detail&255u);
    bool fluidsOnly=mesh && (detail&256u)==0u;
    uint node=terrain.words[root];
    for (;;) {
        if (node==0u || (fluidsOnly && (node&0x40000000u)==0u)) return o;
        int group=int(node>>13)&1023;
        if (group==0 || o.level<=o.lod) break;
        o.level--;
        ivec3 q=(p>>o.level)&1;
        node=terrain.words[root+group*8-7+q.x+2*q.z+4*q.y];
    }
    int entry=base+int(terrain.words[index+1])+2*int(node&8191u);
    uint flags=terrain.words[entry];
    int type=int(flags>>4)&15;
    if (mesh && (flags&512u)==0u && type!=5) return o;
    o.kind=type;
    o.paint=terrain.words[entry+1];
    int size=1<<o.level;
    int bottom=p.y& -size;
    o.low=float(bottom+int((node>>23)&7u));
    int last=o.level==4 ? 15 : int((node>>26)&7u);
    o.high=float(bottom+last)+float(flags&15u)/9.;
    return o;
}

// Exact per-block material for raster hits beyond the local voxel cache.
// Never borrow a coarser octant's representative for a single face.
Octant residentCell(ivec3 local) {
    ivec3 cell=local+originFrame.xyz;
    int page=terrainPage(cell.xz>>4);
    if (page>=0) {
        Octant o=octantAt(page,cell,false);
        if (o.lod==0) return o;
    }
    return Octant(0,-1,0,0u,0.,0.);
}

uvec3 terrainSample(int base,ivec3 cell,Octant o,out bool overhead) {
    uvec3 sky=skyProjection(base,cell.xz);
    overhead=columnKind(sky)!=0 && columnTop(sky)>o.high+.1;
    uint bed=sky.y&0xffff0000u;
    int floorY=int(columnGround(sky));
    // Water under a bridge or a canopy has its own bottom.
    if (o.kind==3 && (overhead || columnKind(sky)!=3)) {
        int y=int(o.low)-1;
        floorY=y+1;
        while (y>=int(terrain.words[base+3])) {
            Octant below=octantAt(base,ivec3(cell.x,y,cell.z),false);
            // A coarse water node may start above the queried Y. Only
            // descend through water that actually contains this cell.
            if (below.kind!=3 || below.low>float(y) || below.high<=float(y)) {
                bed=below.kind==3 ? 0u : below.paint<<16;
                break;
            }
            floorY=int(below.low);
            y=floorY-1;
        }
    }
    return uvec3((uint(int(round(o.high*9.)))&65535u)|(uint(o.kind)<<16),
                 (o.paint&65535u)|bed,uint(floorY));
}

// The nearest interface owns reflection. Further windows attenuate
// transmission during the same ordered walk to the opaque hit or sky.
struct Glazing {
    float t;
    vec3 n;
    uint id;
    vec3 through;
};

vec3 paneTint(vec3 pigment,bool clear) {
    return pow(max(vec3(1e-5),mix(vec3(1.),pigment,clear ? .24 : .69)),vec3(materialScale.w));
}

vec3 paneTint(uint id) {
    return paneTint(unpackUnorm4x8(palette[id].info.x).rgb,(palette[id].info.z&(1u<<25))!=0u);
}

float frameOpacity(float alpha) { return saturate((alpha-.36)*1.5625); }

TerrainHit traceTerrain(vec3 origin,vec3 d,float first,float last,int budget,bool meshes,
                        float glassStart,out Glazing glass) {
    glass=Glazing(-1.,vec3(0.),0u,vec3(1.));
    TerrainHit miss=TerrainHit(-1.,vec3(0.),uvec3(0),0,false,0u);
    if (terrain.ring.z==0 || terrain.ring.w<=-32768) return miss;
    vec3 dir=mix(max(vec3(1e-7),d),min(vec3(-1e-7),d),lessThan(d,vec3(0.)));
    vec3 inv=1./dir;
    ivec3 stepDir=ivec3(sign(dir)), mask=max(stepDir,ivec3(0));
    float y0=origin.y+float(originFrame.y);
    float limit=(float(terrain.ring.w)+.01-y0)*inv.y;
    if (dir.y<0.) first=max(first,limit);
    else last=min(last,limit);
    vec2 lo=vec2(max(terrain.known.xy,terrain.ring.xy-128)*16-originFrame.xz);
    vec2 hi=vec2(min(terrain.known.zw,terrain.ring.xy+128)*16-originFrame.xz);
    vec2 a=(lo-origin.xz)*inv.xz,b=(hi-origin.xz)*inv.xz;
    vec2 enter=min(a,b),leave=max(a,b);
    float t=max(first,max(enter.x,enter.y));
    last=min(last,min(leave.x,leave.y));
    vec3 face=vec3(0,1,0);
    for (int i=0;i<budget && t<last;i++) {
        // Reclassify on exact boundaries using the same multiply as exitT.
        // Keeping XZ relative avoids float precision loss in remote worlds.
        ivec3 local=ivec3(floor(origin+t*dir));
        precise vec3 nearT=(vec3(local+1-mask)-origin)*inv;
        precise vec3 farT=(vec3(local+mask)-origin)*inv;
        local+=stepDir*(ivec3(lessThanEqual(farT,vec3(t)))-ivec3(greaterThan(nearT,vec3(t))));
        ivec3 cell=local+originFrame.xyz;
        ivec2 chunk=cell.xz>>4;
        int base;
        int width=terrainSpan(chunk,base);
        bool vertical=false;
        Octant o=Octant(4,0,0,0u,0.,0.);
        bool shaped=false;
        if (base>=0) {
            bool coveredMesh=false;
#ifdef SKY_BACKGROUND
            int layer=(cell.y>>4)-int(terrain.words[base]);
            if (meshes && uint(layer)<terrain.words[base+1]) {
                int word=2+terrainSlot(chunk)*int(covered[1])+(layer>>5);
                coveredMesh=(covered[word]&(1u<<(layer&31)))!=0u;
            }
#endif
            int top=int(terrain.words[base+2]), low=int(terrain.words[base+3]);
            vertical=(cell.y<top || dir.y<0.) && (cell.y>=low || dir.y>0.);
            if (vertical && cell.y>=low && cell.y<top) {
                o=octantAt(base,cell,coveredMesh);
                // The same cached state outline is used for distant rays
                // and the near voxel grid. A filled node of identical stairs
                // or fences still has a separate outline in every block.
                if (o.kind>=5 && o.lod==0 && (palette[o.paint>>16].info.z&15u)!=0u)
                    shaped=true;
                width=shaped ? 1 : 1<<o.level;
            }
        }
        ivec3 corner=(cell& -width)-originFrame.xyz+mask*width;
        precise vec3 exitT=(vec3(corner)-origin)*inv;
        if (!vertical) exitT.y=1e30;
        float next=min(exitT.x,min(exitT.y,exitT.z));
        if (!(next>t)) break;
        if (o.kind!=0) {
            float hit=t;
            vec3 n=face;
            float end=min(last,next);
            bool found;
            if (shaped) {
                found=outlineHit(o.paint>>16,origin-vec3(local),inv,end,hit,n);
            } else {
                vec2 span=(vec2(o.high,o.low)-y0)*inv.y;
                if (dir.y>0.) span=span.yx;
                hit=max(t,span.x);
                if (t<=span.x) n=vec3(0,-sign(dir.y),0);
                found=hit<min(end,span.y);
            }
            if (found && o.kind==5) {
                uint id=o.paint>>16;
                if (id!=0u && hit>=glassStart) {
                    if (glass.t<0.) glass=Glazing(hit,n,id,vec3(1.));
                    else glass.through*=.96*paneTint(id);
                }
            } else if (found) {
                bool overhead;
                uvec3 data=terrainSample(base,cell,o,overhead);
                return TerrainHit(hit,n,data,o.lod,overhead,o.paint>>16);
            }
        }
        face=next==exitT.x ? vec3(-stepDir.x,0,0) :
             next==exitT.y ? vec3(0,-stepDir.y,0) : vec3(0,0,-stepDir.z);
        t=next;
    }
    return miss;
}
