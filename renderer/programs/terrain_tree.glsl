#include "outline.glsl"

#include "api/distant.glsl"
#ifdef SKY_BACKGROUND
layout(std430,binding=KV_BIND_MODELS) readonly buffer SurfaceCoverage { uint covered[]; };
#endif

struct TerrainHit {
    float t;
    vec3 n;
    uvec3 data; // top in ninths + kind, RGB565 + bed colour, bed Y
    int lod;
    bool overhead;
    uint materials;
};

// A missing voxel says nothing about which medium the receiver is in.
// Only extrapolate the observed water interval, never a cave below it.
float observedWaterDepth(vec3 p) {
    if (!terrestrial || terrain.ring.z==0) return 0.;
    ivec2 col = ivec2(floor(p.xz))+viewOrigin.xz;
    int slotId = terrainPage(col>>4);
    if (slotId<0) return 0.;
    uvec3 data = skyProjection(slotId,col);
    float y = p.y+float(viewOrigin.y);
    if (columnKind(data)!=3 || y<columnGround(data)-.06) return 0.;
    return max(0.,columnTop(data)-y);
}

float islandOverlap(vec3 pos) {
    float range=max(abs(pos.y),length(pos.xz));
    return smoothstep(.865,1.020,range/max(48.,terrainDistance));
}

// Exact per-block material for raster hits beyond the local voxel cache.
// Never borrow a coarser octant's representative for a single face.
Octant residentCell(ivec3 local) {
    ivec3 cell=local+viewOrigin.xyz;
    int page=terrainPage(cell.xz>>4);
    if (page>=0) {
        Octant o=octantAt(page,cell,false);
        if (o.lod==0) return o;
    }
    return Octant(0,-1,0,0u,0.,0.);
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
    return pow(max(vec3(1e-5),mix(vec3(1.),pigment,clear ? .24 : .69)),vec3(quality.glass_tint));
}

vec3 paneTint(uint id) {
    return paneTint(modelTint(id),modelClearGlass(id));
}

float frameOpacity(float alpha) { return saturate((alpha-.36)*1.5625); }

TerrainHit traceTerrain(vec3 origin,vec3 d,float first,float last,int budget,bool meshes,
                        float glassStart,out Glazing glass) {
    glass=Glazing(-1.,vec3(0.),0u,vec3(1.));
    TerrainHit miss=TerrainHit(-1.,vec3(0.),uvec3(0),0,false,0u);
    if (!terrainAvailable()) return miss;
    vec3 dir=mix(max(vec3(1e-7),d),min(vec3(-1e-7),d),lessThan(d,vec3(0.)));
    vec3 inv=1./dir;
    ivec3 stepDir=ivec3(sign(dir)), mask=max(stepDir,ivec3(0));
    float y0=origin.y+float(viewOrigin.y);
    float limit=(float(terrain.ring.w)+.01-y0)*inv.y;
    if (dir.y<0.) first=max(first,limit);
    else last=min(last,limit);
    ivec4 bounds=terrainBounds();
    vec2 lo=vec2(bounds.xy-viewOrigin.xz),hi=vec2(bounds.zw-viewOrigin.xz);
    vec2 a=(lo-origin.xz)*inv.xz,b=(hi-origin.xz)*inv.xz;
    vec2 enter=min(a,b),leave=max(a,b);
    float t=max(first,max(enter.x,enter.y));
    last=min(min(last,terrainExit(origin-eye,d)),min(leave.x,leave.y));
    vec3 face=vec3(0,1,0);
    for (int i=0;i<budget && t<last;i++) {
        // Reclassify on exact boundaries using the same multiply as exitT.
        // Keeping XZ relative avoids float precision loss in remote worlds.
        ivec3 local=ivec3(floor(origin+t*dir));
        precise vec3 nearT=(vec3(local+1-mask)-origin)*inv;
        precise vec3 farT=(vec3(local+mask)-origin)*inv;
        local+=stepDir*(ivec3(lessThanEqual(farT,vec3(t)))-ivec3(greaterThan(nearT,vec3(t))));
        ivec3 cell=local+viewOrigin.xyz;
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
            ivec2 heights=terrainHeights(base);
            int top=heights.y, low=heights.x;
            vertical=(cell.y<top || dir.y<0.) && (cell.y>=low || dir.y>0.);
            if (vertical && cell.y>=low && cell.y<top) {
                o=octantAt(base,cell,coveredMesh);
                // The same cached state outline is used for distant rays
                // and the near voxel grid. A filled node of identical stairs
                // or fences still has a separate outline in every block.
                if (o.kind>=5 && o.lod==0 && modelBoxCount(o.paint>>16)!=0u)
                    shaped=true;
                width=shaped ? 1 : 1<<o.level;
            }
        }
        ivec3 corner=(cell& -width)-viewOrigin.xyz+mask*width;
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
