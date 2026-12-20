// Rectangles are measured in the owning texture's pixels. The map selector
// chooses between an animated game sprite and the packed plane texture.
struct LabSample {
    vec3 normal;
    float ao;
    vec4 spec;
    uint flags;
};

#ifndef LAB_NORMAL
#define LAB_NORMAL LAB_ATLAS
#endif
#ifndef LAB_SPECULAR
#define LAB_SPECULAR LAB_ATLAS
#endif
#ifndef LAB_SINGLE
#include "api/lab_index.glsl"
#endif

float labLevel(sampler2D source,vec2 dx, vec2 dy, vec2 extent) {
    float level = log2(max(1.,max(length(dx*extent),length(dy*extent))));
    return min(level,float(textureQueryLevels(source)-1));
}

vec2 labCoord(vec4 rect, vec2 st, float mip) {
    vec2 inset = min(vec2(.5*exp2(ceil(mip))),.5*rect.zw);
    return rect.xy+clamp(st*rect.zw,inset,rect.zw-inset);
}

// Low byte = four two-bit lane selectors. The next nibble marks the
// components stored in the atlas. All other bytes come from the constant.
vec4 labChannels(vec4 value,uvec2 code) {
    bvec4 live=notEqual(code.x & uvec4(256,512,1024,2048),uvec4(0));
    return mix(unpackUnorm4x8(code.y),value,live);
}

vec4 labSwizzle(vec4 lanes, uvec2 code) {
    uvec4 shift=uvec4(0,2,4,6);
    uvec4 at=(uvec4(code.x)>>shift)&3u;
    return labChannels(vec4(lanes[at.r],lanes[at.g],lanes[at.b],lanes[at.a]),code);
}

float labMapLevel(sampler2D source,vec2 dx,vec2 dy,vec2 size,uvec2 code) {
    if (code.x==0u) return labLevel(source,dx,dy,size);
    float level=log2(max(1.,max(length(dx*size),length(dy*size))));
    return min(level,float((code.x>>16u)&255u));
}

vec4 labNormal(vec4 rect, vec2 st, float level, uvec2 code) {
#ifndef LAB_SINGLE
    if (code.x!=0u) {
        if ((code.x&0xf00u)==0u) return unpackUnorm4x8(code.y);
        vec2 uv=labCoord(rect,st,level)/textureSize(u_LabPlanes,0);
        return labChannels(textureLod(u_LabPlanes,uv,level),code);
    }
#endif
    return textureLod(LAB_NORMAL,labCoord(rect,st,level)/textureSize(LAB_NORMAL,0),level);
}

vec4 labSpecular(ivec2 pos,int level,uvec2 code) {
#ifndef LAB_SINGLE
    if (code.x!=0u) {
        if ((code.x&0xf00u)==0u) return unpackUnorm4x8(code.y);
        return labSwizzle(texelFetch(u_LabPlanes,pos,level),code);
    }
#endif
    return texelFetch(LAB_SPECULAR,pos,level);
}

#ifndef LAB_RAY
float labHeight(ivec2 pixel,uvec2 code) {
#ifndef LAB_SINGLE
    // The caller only traces a map if its height range is nonzero.
    if (code.x!=0u) return texelFetch(u_LabPlanes,pixel,0).a;
#endif
    return texelFetch(LAB_NORMAL,pixel,0).a;
}

// XY are continuous cell coordinates, Z is depth below the original face.
// Each cell spans an exact rectangle of equal height in the normal texture.
// Trace both the eye ray (increasing Z) and light ray (decreasing Z).
bool labTrace(vec4 rect, uvec2 code, vec2 grid, vec3 start, vec2 slope, float limit, bool shadow,
              out vec3 hit, out vec2 wall, out ivec2 cell) {
    vec2 delta=slope*grid;
    ivec2 stepDir=ivec2(sign(delta));
    vec2 stride=1./max(abs(delta),vec2(1e-20));
    vec2 edge=mix(fract(start.xy),1.-fract(start.xy),greaterThanEqual(delta,vec2(0.)))*stride;
    vec2 cellSize=rect.zw/grid;
    float enter=0.;
    wall=vec2(0.);
    cell=ivec2(floor(start.xy));
    // Monotone traversal ends at the sprite edge or the measured height bound.
    while (all(greaterThanEqual(cell,ivec2(0))) && all(lessThan(cell,ivec2(grid)))) {
        ivec2 pixel=ivec2(rect.xy)+ivec2((vec2(cell)+.5)*cellSize);
        float depth=1.-labHeight(pixel,code);
        float leave=min(edge.x,edge.y);
        if (shadow) {
            if (start.z-enter>depth+1e-6) return true;
        } else if (depth<=leave) {
            // A raised column can be entered through its side before the ray
            // reaches the floor of the previous cell.
            if (depth>=enter) wall=vec2(0.);
            float t=max(enter,depth);
            hit=vec3(start.xy+delta*t,t);
            return true;
        }
        if (leave>=limit) break;
        bvec2 axes=lessThanEqual(edge,vec2(leave));
        ivec2 stepCell=mix(ivec2(0),stepDir,axes);
        cell+=stepCell;
        wall=-vec2(stepCell);
        edge+=mix(vec2(0.),stride,axes);
        enter=leave;
    }
    return false;
}

void labRelief(inout vec2 st, vec4 rect, uvec2 code, vec4 grid, vec2 u, vec2 v, vec3 t, vec3 b,
               vec3 n, vec3 p, vec3 light, float depth, out vec3 side, out float shadow) {
    side=vec3(0.);
    shadow=0.;
    if (depth<=0. || grid.w<=grid.z) return;
    float footprint=max(length(u*grid.xy),length(v*grid.xy));
    float weight=1.-smoothstep(.5,1.5,footprint);
    if (weight<=0.) return;
    // LabPBR height spans a quarter of a texture repeat. Reduce displacement
    // before tracing when the columns become smaller than a screen pixel.
    float scale=.25*depth*weight;
    vec2 slope=scale*vec2(dot(t,p),dot(b,p))/max(abs(dot(p,n)),1e-7);
    vec3 hit;
    vec2 wall;
    ivec2 cell;
    if (!labTrace(rect,code,grid.xy,vec3(st*grid.xy,0.),slope,grid.w,false,hit,wall,cell)) return;

    // Keep the true intersection for visibility. Filter colour and material
    // on the hit side only, never across a step into the adjacent column.
    vec2 inset=min(vec2(.5),.5*grid.xy/rect.zw);
    st=(vec2(cell)+clamp(hit.xy-vec2(cell),inset,1.-inset))/grid.xy;
    if (any(notEqual(wall,vec2(0.)))) side=weight*normalize(t*wall.x+b*wall.y);

    float nl=dot(n,light);
    if (nl<=0. || hit.z<=grid.z+1e-6) return;
    vec2 sun=scale*vec2(dot(t,light),dot(b,light))/nl;
    // Begin just outside a wall, on its visible side.
    hit.xy+=wall*1e-4;
    vec3 blocker;
    if (labTrace(rect,code,grid.xy,hit,sun,hit.z-grid.z,true,blocker,wall,cell)) shadow=weight;
}
#endif

// relief.xy is the key light in its XY orbit, z is height scale, w is normal strength.
LabSample sampleLab(inout vec2 uv, vec2 du, vec2 dv, vec3 n, vec3 p, vec3 dx, vec3 dy, vec4 relief, int id) {
    LabSample value = LabSample(n,1.,vec4(0.),0u);
    vec2 size=vec2(textureSize(LAB_ATLAS,0));
#ifdef LAB_SINGLE
    uvec4 codes=uvec4(0);
    vec4 base=vec4(0.,0.,size);
    vec2 st=fract(uv);
    vec4 normalMap=vec4(0.), specMap=vec4(0.);
#ifdef LAB_HAS_N
    normalMap.zw=vec2(textureSize(LAB_NORMAL,0));
#endif
#ifdef LAB_HAS_S
    specMap.zw=vec2(textureSize(LAB_SPECULAR,0));
#endif
#else
    vec2 at=uv*size;
    if (id<0) id=labMaterial(ivec2(clamp(at,vec2(0.),size-1.)));
    if (id==0) return value;
    int i=1+(id-1)*5;
    uvec4 codes=uvec4(labEntry(i+4));
    vec4 base=vec4(labEntry(i));
    if (base.z==0.) return value;
    vec2 st=clamp((at-base.xy)/base.zw,vec2(0.),vec2(1.));
    vec4 normalMap=vec4(labEntry(i+1)), specMap=vec4(labEntry(i+2));
#endif
    vec2 u=du*size/base.zw, v=dv*size/base.zw;
    if (normalMap.z>0.) {
        float lod = labMapLevel(LAB_NORMAL,u,v,normalMap.zw,codes.xy);
        float det = u.x*v.y-u.y*v.x;
        vec3 t = dx*v.y-dy*u.y, b=dy*u.x-dx*v.x;
        if (abs(det)>1e-20 && min(dot(t,t),dot(b,b))>1e-30) {
            t=normalize(t)*sign(det);
            b=normalize(b)*sign(det); // DirectX, +V is down
            vec3 side=vec3(0.);
            float shadow=0.;
#ifndef LAB_RAY
#ifdef LAB_SINGLE
            vec4 grid=vec4(normalMap.zw,0.,1.);
#else
            vec4 grid=vec4(labEntry(i+3));
            grid.zw/=255.;
#endif
            labRelief(st,normalMap,codes.xy,grid,u,v,t,b,n,p,vec3(relief.xy,0.),relief.z,side,shadow);
            uv=labCoord(base,st,labLevel(LAB_ATLAS,u,v,base.zw))/size;
#endif
            vec4 data=labNormal(normalMap,st,lod,codes.xy);
            vec2 xy=2.*data.rg-1.;
            float z=sqrt(max(0.,1.-dot(xy,xy)));
            vec3 mapped=(t*xy.x+b*xy.y)*relief.w+n*mix(1.,z,min(1.,relief.w));
            value.normal=normalize(mapped*(1.-length(side))+side);
            value.ao=data.b;
            value.flags=1u | (uint(round(shadow*63.))<<2);
        }
    }
    if (specMap.z>0.) {
        // G and B have categorical ranges, A=255 is a sentinel.
        float level=round(labMapLevel(LAB_SPECULAR,u,v,specMap.zw,codes.zw));
        ivec2 pos=ivec2(labCoord(specMap,st,level)*exp2(-level));
        value.spec=labSpecular(pos,int(level),codes.zw);
        value.flags|=2u;
    }
    return value;
}
