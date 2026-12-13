#include "emission.glsl"
#include "finish.glsl"
// Resolve isolated emitters against the surface, moderate groups in
// the shared grid, and unbounded aggregates through LocalLight.
const int TILE_WORDS = lights.length()/2048;
const int LAMP_LIMIT = TILE_WORDS-2;
const int DETAIL_LIMIT = 8;
int lightTile(vec3 p) {
    ivec3 t = clamp(ivec3(floor(p)),ivec3(0),extent-1)>>3;
    return TILE_WORDS*(t.x+16*(t.z+16*t.y));
}

float crowdCoverage(int tile,vec3 p,int budget) {
    uint mask = lights[tile+1];
    if (mask==0u) return 0.;
    if (lights[tile]>uint(budget)) return 1.;
    vec3 local = fract(p*.125)*8.-4.;
    float weight = 0.;
    while (mask!=0u) {
        int i = findLSB(mask);
        mask &= mask-1u;
        vec3 delta = vec3(i%3,(i/9)%3,(i/3)%3)-1.;
        vec3 v = max(abs(local-8.*delta)-4.,vec3(0.));
        float dist2 = dot(v,v);
        if (dist2>=25.) continue;
        int other = tile+TILE_WORDS*int(dot(delta,vec3(1.,256.,16.)));
        float density = smoothstep(.5*float(budget),float(budget+1),float(lights[other]));
        weight = max(weight,density*(1.-smoothstep(0.,25.,dist2)));
    }
    return weight;
}

// Rays to the four corners of a square emitter. A full cube projects to
// at least the light's width in both transverse axes. Its projected bounds
// therefore clip a rectangle anchored at one or more of those corners.
vec2 projectedOccluder(vec3 p,vec3 delta,vec3 box,int axis,vec2 corner,float radius) {
    int x = (axis+1)%3, y = (axis+2)%3;
    vec3 a = box-p;
    vec3 b = a+1.;
    float front = max(.0001,min(a[axis]/delta[axis],b[axis]/delta[axis]));
    float back = max(front,max(a[axis]/delta[axis],b[axis]/delta[axis]));
    vec2 hi = mix(-vec2(a[x],a[y]),vec2(b[x],b[y]),lessThan(corner,vec2(0.)));
    vec2 edge = max(hi/front,hi/back)+corner*vec2(delta[x],delta[y]);
    return clamp(.5+.5*edge/radius,0.,1.);
}

// Exact area of the complement of four corner rectangles. Sweep along U
// between the sorted rectangle edges and subtract the union along V.
float apertureArea(vec4 widths,vec4 heights) {
    vec4 u = vec4(widths.xy,1.-widths.zw);
    vec4 b = vec4(min(u.xy,u.zw),max(u.xy,u.zw));
    vec4 c = vec4(min(b.xz,b.yw),max(b.xz,b.yw));
    vec4 cuts = vec4(c.x,min(c.y,c.z),max(c.y,c.z),c.w);
    float area = 0., x0 = 0.;
    for (int i=0;i<=4;i++) {
        float x1 = i<4 ? cuts[i] : 1.;
        float mid = .5*(x0+x1);
        vec4 h = heights*vec4(lessThan(vec4(mid,mid,1.-mid,1.-mid),widths));
        area += max(0.,1.-max(h.x,h.z)-max(h.y,h.w))*(x1-x0);
        x0 = x1;
    }
    return area;
}

vec3 lampVisibility(vec3 p,vec3 delta,vec3 d,ivec3 cell,uint type,bool area) {
    if (!area) {
        Hit center = traceTo(p,d,26,true,cell);
        return kind(center.data)==0u ? transmission(center) : vec3(0.);
    }
    float radius = type==2u ? .46 : type==7u ? .083 : .16;
    vec3 ad = abs(d);
    int axis = ad.x>max(ad.y,ad.z) ? 0 : ad.y>ad.z ? 1 : 2;
    vec3 sum = vec3(0.);
    float passed = 0.;
    vec4 width = vec4(0.), height = vec4(0.);
    for (int j=0;j<4;j++) {
        vec2 corner = 2.*vec2(j>>1,j&1)-1.;
        vec3 dir = delta;
        dir[(axis+1)%3] += radius*corner.x;
        dir[(axis+2)%3] += radius*corner.y;
        dir = normalize(dir);
        Hit probe = traceTo(p,dir,26,true,cell);
        if (kind(probe.data)==0u) {
            sum += transmission(probe);
            passed++;
        } else if (kind(probe.data)==2u) {
            vec3 box = floor(p+dir*probe.t-.001*probe.normal);
            vec2 size = projectedOccluder(p,delta,box,axis,corner,radius);
            width[j] = size.x;
            height[j] = size.y;
        } else {
            width[j] = .5;
            height[j] = .5;
        }
    }
    if (passed==4.) return sum*.25;
    float visible = apertureArea(width,height);
    if (passed>0.) return sum*(visible/passed);
    if (visible<.001) return vec3(0.);
    Hit center = traceTo(p,d,26,true,cell);
    return kind(center.data)==0u ? transmission(center)*visible : vec3(0.);
}

vec3 lampRays(vec3 p,vec3 n,bool isotropic,int tile,bool area,Highlight h,out vec3 specular,out vec3 first) {
    first = vec3(0.);
    specular = vec3(0.);
    vec3 sum = vec3(0.);
    int count = min(int(lights[tile]),isotropic ? LAMP_LIMIT : DETAIL_LIMIT);
    for (int i=0;i<count;i++) {
        uint encoded = lights[tile+2+i];
        ivec3 cell = ivec3((uvec3(encoded)>>uvec3(0,14,7))&uvec3(127,63,127));
        uvec2 emitter = voxel(cell);
        float e = emission(emitter);
        vec3 shift = vec3(.5,kind(emitter)==7u ? .65 : .5,.5);
        vec3 delta = vec3(cell)+shift-p;
        float r2 = dot(delta,delta);
        float radius = min(14.,4.+e*15.);
        float falloff = 1.-r2/(radius*radius);
        if (falloff<=0. || e<=0.) continue;
        vec3 d = delta*inversesqrt(max(.0001,r2));
        float factor = isotropic ? .25 : dot(n,d);
        if (factor<=.001) continue;
        float intensity = 5.8*e*e*sqrt(e)*lampGain(e)*falloff*falloff/(r2+.38);
        vec3 trans = lampVisibility(p,delta,d,cell,kind(emitter),area);
        vec3 source = trans*pigment(emitter)*intensity;
        sum += source*factor;
        if (isotropic) first += d*(luminance(source)*factor);
        if (h.alpha2>0.) {
            float size = kind(emitter)==2u ? .46 : kind(emitter)==7u ? .083 : .16;
            float radius2 = size*size/(r2+size*size);
            specular += source*max(0.,dot(h.normal,d))*ggx(h,d,radius2);
        }
    }
    return sum;
}

vec3 localRadiance(vec3 p,vec3 n,vec3 estimate,float coverage,bool area,Highlight h,out vec3 specular) {
    specular = vec3(0.);
    if (coverage<=0.) return estimate;
    vec3 origin = p+.026*n;
    int tile = lightTile(origin);
    if (lights[tile]==0u) return estimate;
    float detail = coverage*(1.-crowdCoverage(tile,origin,DETAIL_LIMIT));
    if (detail<=0.) return estimate;
    vec3 unused;
    vec3 lit = lampRays(origin,n,false,tile,area,h,specular,unused);
    specular *= detail;
    return mix(estimate,lit,detail);
}
