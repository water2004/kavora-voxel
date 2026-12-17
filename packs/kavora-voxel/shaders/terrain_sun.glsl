// World-space light columns use the same optical model as the local
// atlas, with full float depths so a tall building and its receiver need
// not fit inside the local clip. Depth increases away from the sun.
struct SunColumn {
    float solid;
    float first;
    float last;
    vec3 through;
};

SunColumn openColumn() {
    return SunColumn(1e30,1e30,-1e30,vec3(1.));
}

// Walk from the light-facing boundary down to a receiver (or a complete
// virtual column). The orbit is in XY, so the Z coordinate is invariant.
SunColumn traceSunColumn(vec3 p,vec3 L,float end) {
    SunColumn result=openColumn();
    int z=int(floor(p.z))+originFrame.z;
    if ((z>>4)<terrain.known.y || (z>>4)>=terrain.known.w) return result;
    float top=float(terrain.ring.w-originFrame.y);
    vec2 d=-L.xy;
    ivec2 stepDir=ivec2(d.x<0. ? -1 : 1,-1);
    ivec2 edge=max(stepDir,ivec2(0));
    vec2 inv=vec2(stepDir)/max(abs(d),vec2(1e-20));
    vec2 bounds=vec2(ivec2(max(terrain.known.x,terrain.ring.x-128),
                          min(terrain.known.z,terrain.ring.x+128))*16-originFrame.x);
    vec2 span=(bounds-p.x)*inv.x;
    float t=max(min(span.x,span.y),(top-p.y)*inv.y);
    // The archive uses a signed short for section bounds. This also
    // closes a vertical ray when its X slab has no finite exit.
    end=min(end,min(max(span.x,span.y),(float(-32768-originFrame.y)-p.y)*inv.y));
    if (t>=end) return result;

    ivec3 cell=ivec3(floor(p+vec3(t*d,0.)))+originFrame.xyz;
    // Select the interior side at an exact negative boundary.
    precise vec2 initial=(vec2(cell.xy+edge-originFrame.xy)-p.xy)*inv;
    cell.xy+=stepDir*ivec2(lessThanEqual(initial,vec2(t)));
    int page=-1, width=16;
    bool newChunk=true;
    float wet=0.;
    while(t<end) {
        Octant o=Octant(4,0,0,0u,0.,0.);
        if (newChunk) width=terrainSpan(cell.xz>>4,page);
        // Empty space above this chunk extends all the way to its top
        // section. Jump there in one step, or stop at the X boundary.
        int ceiling=-32768;
        if (page>=0 && cell.y>=int(terrain.words[page+3]))
            ceiling=int(terrain.words[page+2]);
        bool inside=cell.y<ceiling;
        if (inside) o=octantAt(page,cell,false);

        // A homogeneous node of leaves, glass or partial blocks still
        // contains an optical boundary per block.
        int side=inside ? 1<<(o.kind>=4 ? o.lod : o.level) : width;
        ivec2 corner=cell.xy & -side;
        if (!inside) corner.y=ceiling;
        precise vec2 planes=(vec2(corner+edge*side-originFrame.xy)-p.xy)*inv;
        float next=min(end,min(planes.x,planes.y));
        if (!(next>t)) break;

        if (o.kind>=2) {
            float hit=t,stop=next;
            vec3 local=p-vec3(cell-originFrame.xyz);
            uint id=o.paint>>16;
            bool shaped=o.kind>=5 && o.lod==0 && (palette[id].info.z&15u)!=0u;
            vec3 normal=vec3(0.);
            if (shaped) {
                if (!outlineHit(id,local,vec3(inv,1e20),next,hit,normal)) hit=next;
            } else {
                // Retain both ends of an occupied interval, including the
                // underside of a span. A column top alone cannot do this.
                hit=max(t,(o.high-float(originFrame.y)-p.y)*inv.y);
                stop=min(next,(o.low-float(originFrame.y)-p.y)*inv.y);
            }
            if (hit<stop) {
                if (o.kind==3) {
                    wet+=stop-hit;
                    result.first=min(result.first,hit);
                    result.last=stop;
                } else if (o.kind==4) {
                    vec2 near=(vec2(corner+(1-edge)*side-originFrame.xy)-p.xy)*inv;
                    vec3 n=near.x>near.y ? vec3(-stepDir.x,0,0) : vec3(0,1,0);
                    float alpha=surfaceTexel(uvec2(id,0),local-hit*L,n,0.).a;
                    if (alpha>.1) {
                        result.through*=mix(vec3(1.),vec3(.26,.43,.16),alpha);
                        result.first=min(result.first,hit);
                        result.last=hit;
                    }
                } else if (o.kind==5) {
                    result.through*=glassTransmission(uvec2(id,0));
                    result.first=min(result.first,hit);
                    result.last=hit;
                } else {
                    result.solid=hit;
                    break;
                }
            }
        }
        if (next>=end) break;
        int old=cell.x>>4;
        ivec2 at=ivec2(floor(p.xy+next*d))+originFrame.xy;
        cell.xy=clamp(at,corner,corner+side-1);
        cell.xy+=stepDir*ivec2(lessThanEqual(planes,vec2(next)));
        newChunk=(cell.x>>4)!=old;
        if (!inside) {
            cell.y=planes.y<=next ? ceiling-1 : at.y;
            if ((float(cell.y-originFrame.y)-p.y)*inv.y<=next) cell.y--;
        }
        t=next;
    }
    result.through*=exp(-WATER_EXTINCTION*wet);
    return result;
}

vec3 terrainBeam(vec3 p,vec3 L) {
    if (!terrestrial) return vec3(ridgeLight(p,L,0.));
    if (terrain.ring.z==0 || p.y>=float(terrain.ring.w-originFrame.y)) return vec3(1.);
    SunColumn col=traceSunColumn(p,L,0.);
    return col.solid<0. ? vec3(0.) : col.through;
}
