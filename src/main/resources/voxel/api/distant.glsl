#ifndef KV_TERRAIN_OCTREE
#define KV_TERRAIN_OCTREE
// DistantWindow + TerrainPage. All addresses within a page are relative
// uint indices. Never follow a directory entry without checking its tag.
layout(std430,binding=KV_INPUT_TERRAIN_OCTREE) readonly buffer Distant {
    ivec4 ring;
    ivec4 known;
    ivec4 windowInfo; // display radius (blocks), resident half-width (chunks)
    ivec4 sectors[256];
    ivec4 directory[65536];
    uint words[];
} terrain;

// Horizontal window radius in blocks. All returned heights are absolute.
#define archiveRadius float(terrain.windowInfo.x)
// Exit from the camera-centred horizontal coverage circle. Origin is
// relative to the eye, so secondary rays obey the same boundary.
float terrainExit(vec3 relative,vec3 dir) {
    float a=dot(dir.xz,dir.xz);
    float b=dot(relative.xz,dir.xz);
    float c=dot(relative.xz,relative.xz)-archiveRadius*archiveRadius;
    if (a==0.) return c<=0. ? 1e30 : 0.;
    float h=b*b-a*c;
    return h<0. ? 0. : max(0.,(sqrt(h)-b)/a);
}
const int TERRAIN_WATER=3, TERRAIN_LEAVES=4, TERRAIN_GLASS=5;
const int TERRAIN_PARTIAL=6, TERRAIN_EMISSIVE=7;
bool terrainAvailable() { return terrain.ring.z!=0 && terrain.ring.w>-32768; }
// Absolute block coordinates, right and upper bounds exclusive.
ivec4 terrainBounds() {
    return 16*ivec4(max(terrain.known.xy,terrain.ring.xy-terrain.windowInfo.y),min(terrain.known.zw,terrain.ring.xy+terrain.windowInfo.y));
}
int terrainCeiling() { return terrain.ring.w; }
ivec2 terrainHeights(int page) { return ivec2(terrain.words[page+3],terrain.words[page+2]); }

int terrainSlot(ivec2 chunk) { return (chunk.x&255)+((chunk.y&255)<<8); }
int terrainPage(ivec2 chunk) {
    if (terrain.ring.z==0 || any(greaterThanEqual(uvec2(chunk-terrain.ring.xy+terrain.windowInfo.y),uvec2(terrain.windowInfo.y*2)))) return -1;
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

// Highest observed surface and its bed in this column.
uvec3 skyProjection(int base,ivec2 column) {
    if (base<0 || int(terrain.words[base+2])<=-32768) return uvec3(0);
    int lod=int(terrain.words[base+4]);
    ivec2 p=(column&15)>>lod;
    int i=base+int(terrain.words[base+7])+2*(p.x+p.y*(16>>lod));
    uint bed=terrain.words[i+1];
    return uvec3(terrain.words[i],bed&0xffff0000u,bed&65535u);
}

struct Octant {
    int level;  // log2 of traversal width, independent of material detail
    int lod;
    int kind;
    uint paint; // state handle (upper 16), biome-tinted RGB565 (lower 16)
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
    if (mesh && (flags&512u)==0u && type!=TERRAIN_GLASS) return o;
    o.kind=type;
    o.paint=terrain.words[entry+1];
    int size=1<<o.level;
    int bottom=p.y& -size;
    o.low=float(bottom+int((node>>23)&7u));
    int last=o.level==4 ? 15 : int((node>>26)&7u);
    o.high=float(bottom+last)+float(flags&15u)/9.;
    return o;
}

uvec3 terrainSample(int base,ivec3 cell,Octant o,out bool overhead) {
    uvec3 sky=skyProjection(base,cell.xz);
    overhead=columnKind(sky)!=0 && columnTop(sky)>o.high+.1;
    uint bed=sky.y&0xffff0000u;
    int floorY=int(columnGround(sky));
    // Water under a bridge or a canopy has its own bottom.
    if (o.kind==TERRAIN_WATER && (overhead || columnKind(sky)!=TERRAIN_WATER)) {
        int y=int(o.low)-1;
        floorY=y+1;
        while (y>=int(terrain.words[base+3])) {
            Octant below=octantAt(base,ivec3(cell.x,y,cell.z),false);
            // A coarse water node may start above the queried Y. Only
            // descend through water that actually contains this cell.
            if (below.kind!=TERRAIN_WATER || below.low>float(y) || below.high<=float(y)) {
                bed=below.kind==TERRAIN_WATER ? 0u : below.paint<<16;
                break;
            }
            floorY=int(below.low);
            y=floorY-1;
        }
    }
    return uvec3((uint(int(round(o.high*9.)))&65535u)|(uint(o.kind)<<16),
                 (o.paint&65535u)|bed,uint(floorY));
}

uint terrainState(Octant o) { return o.paint>>16; }
vec3 terrainColor(uint paint) {
    return vec3((paint>>11)&31u,(paint>>5)&63u,paint&31u)/vec3(31.,63.,31.);
}
#endif
