// Shared by the Sodium and distant mesh fragment shaders. All rectangles
// are in physical atlas pixels. Each map has its own size and mip footprint.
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
vec4 labEntry(int i) {
    int width = textureSize(u_LabIndex,0).x/4;
    ivec2 p=ivec2(4*(i%width),i/width);
    return vec4(texelFetch(u_LabIndex,p,0).x, texelFetch(u_LabIndex,p+ivec2(1,0),0).x,
                texelFetch(u_LabIndex,p+ivec2(2,0),0).x, texelFetch(u_LabIndex,p+ivec2(3,0),0).x);
}

#endif

float labLevel(sampler2D source,vec2 dx, vec2 dy, vec2 extent) {
    float level = log2(max(1.,max(length(dx*extent),length(dy*extent))));
    return min(level,float(textureQueryLevels(source)-1));
}

vec2 labCoord(vec4 rect, vec2 st, float mip) {
    vec2 inset = min(vec2(.5*exp2(ceil(mip))),.5*rect.zw);
    return rect.xy+clamp(st*rect.zw,inset,rect.zw-inset);
}

vec4 labNormal(vec4 rect, vec2 st, float level) {
    return textureLod(LAB_NORMAL,labCoord(rect,st,level)/textureSize(LAB_NORMAL,0),level);
}

// Walk the first height crossing and refine it to the projected pixel.
// The maximum layer depth in LabPBR 1.3 is 1/4 texture repeat. Bound
// work by the sprite edge and the number of resolvable texels along it.
vec2 labParallax(vec2 st, vec2 ray, vec4 rect, float level) {
    vec2 edge = (step(vec2(0.),ray)-st)/max(abs(ray),vec2(1e-8))*sign(ray);
    edge = mix(edge,vec2(1.),lessThan(abs(ray),vec2(1e-8)));
    float stop = min(1.,min(edge.x,edge.y));
    float span = length(ray*rect.zw)*exp2(-level);
    if (span*stop<=.5 || labNormal(rect,st,level).a>=1.) return st;
    int steps = int(ceil(sqrt(span*stop)));
    float lo=0., hi=0.;
    for (int i=1; i<=steps; ++i) {
        hi = stop*float(i)/float(steps);
        if (hi>=1.-labNormal(rect,st+hi*ray,level).a) break;
        lo=hi;
    }
    if (lo==hi) return st; // open edge, never sample a neighbouring sprite
    int refine = int(ceil(log2(max(1.,(hi-lo)*span*2.))));
    for (int i=0; i<refine; ++i) {
        float mid = .5*(lo+hi);
        if (mid>=1.-labNormal(rect,st+mid*ray,level).a) hi=mid;
        else lo=mid;
    }
    return st+ray*(.5*(lo+hi)*smoothstep(.5,1.5,span*stop));
}

LabSample sampleLab(inout vec2 uv, vec2 du, vec2 dv, vec3 n, vec3 p, vec3 dx, vec3 dy) {
    LabSample value = LabSample(n,1.,vec4(0.),0u);
#ifdef LAB_SINGLE
    vec4 header=vec4(0.,0.,textureSize(LAB_ATLAS,0));
    vec4 base=vec4(0.,0.,header.zw);
    vec2 st=fract(uv);
    vec4 normalMap=vec4(0.), specMap=vec4(0.);
#ifdef LAB_HAS_N
    normalMap.zw=vec2(textureSize(LAB_NORMAL,0));
#endif
#ifdef LAB_HAS_S
    specMap.zw=vec2(textureSize(LAB_SPECULAR,0));
#endif
    {
#else
    vec4 header = labEntry(0);
    vec2 at = uv*header.zw;
    ivec2 tile = ivec2(at/header.x);
    ivec2 list = ivec2(labEntry(1+tile.x+int(header.y)*tile.y).xy);
    for (int j=0; j<list.y; ++j) {
        int i=list.x+j*3;
        vec4 base=labEntry(i);
        vec2 st=(at-base.xy)/base.zw;
        if (any(lessThan(st,vec2(0.))) || any(greaterThanEqual(st,vec2(1.)))) continue;
        vec4 normalMap=labEntry(i+1), specMap=labEntry(i+2);
#endif
        vec2 u=du*header.zw/base.zw, v=dv*header.zw/base.zw;
        if (normalMap.z>0.) {
            float lod = labLevel(LAB_NORMAL,u,v,normalMap.zw);
            float det = u.x*v.y-u.y*v.x;
            vec3 t = dx*v.y-dy*u.y, b=dy*u.x-dx*v.x;
            if (abs(det)>1e-20 && min(dot(t,t),dot(b,b))>1e-30) {
                t=normalize(t)*sign(det);
                b=normalize(b)*sign(det); // DirectX, +V is down
#ifndef LAB_RAY
                vec2 ray=.25*vec2(dot(t,p),dot(b,p))/max(abs(dot(p,n)),1e-7);
                st=labParallax(st,ray,normalMap,lod);
                uv=labCoord(base,st,labLevel(LAB_ATLAS,u,v,base.zw))/header.zw;
#endif
                vec4 data=labNormal(normalMap,st,lod);
                vec2 xy=2.*data.rg-1.;
                float z=sqrt(max(0.,1.-dot(xy,xy)));
                value.normal=normalize(t*xy.x+b*xy.y+n*z);
                value.ao=data.b;
                value.flags=1u;
            }
        }
        if (specMap.z>0.) {
            // G and B have categorical ranges, A=255 is a sentinel.
            float level=round(labLevel(LAB_SPECULAR,u,v,specMap.zw));
            ivec2 pos=ivec2(labCoord(specMap,st,level)*exp2(-level));
            value.spec=texelFetch(LAB_SPECULAR,pos,int(level));
            value.flags|=2u;
        }
#ifndef LAB_SINGLE
        break;
#endif
    }
    return value;
}
