#ifndef GROUND_FILM_GLSL
#define GROUND_FILM_GLSL
#include "noise.glsl"

// Oriented low points in the paving, with analytic world-space slope.
// The clip origin advances in 16 m steps. A 4096 m wrap and dyadic axes
// keep every corner registered, even millions of blocks from the origin.
vec2 pavingUV(mat2 axis,vec2 local) {
    // The origin is aligned to 16 m, so its transformed phase is integral.
    vec2 phase = axis*vec2(viewOrigin.xz & 4095);
    return axis*local + vec2(ivec2(phase) & 511);
}
vec3 pavingHollows(vec2 q) {
    const mat2 axis = mat2(.75,.375,-.375,.75);
    vec2 uv = pavingUV(axis,q);
    ivec2 i = ivec2(floor(uv));
    uvec4 x = uvec4(i.x+ivec4(0,1,0,1))&511u;
    uvec4 z = uvec4(i.y+ivec4(0,0,1,1))&511u;
    uvec4 h = x*0x73b48d13u ^ z*0x8da6b343u ^ 29u*0xd8163841u;
    h = (h^(h>>16u))*0x7feb352du;
    vec4 a = vec4(h^(h>>13u))*exp2(-32.);
    vec2 f = fract(uv);
    vec2 w = f*f*(3.-2.*f);
    vec2 cols = mix(a.xz,a.yw,w.x);
    vec2 slope = 6.*f*(1.-f)*vec2(mix(a.y-a.x,a.w-a.z,w.y),cols.y-cols.x);
    return vec3(mix(cols.x,cols.y,w.y),slope*axis);
}

// A downhill step drains the edge. A raised lip or neighbouring covered
// column ends the open pool. Never move water across a height-map boundary.
float poolSupport(vec2 p,ivec2 cell,int height) {
    vec2 f = fract(p);
    vec2 edge = min(f,1.-f);
    float support = 1.;
    if (edge.x<.14) {
        ivec2 next = worldPrecipitation(cell+ivec2(f.x<.5 ? -1 : 1,0));
        if (next.x!=height || next.y!=1) support *= smoothstep(.012,next.x<height ? .14 : .08,edge.x);
    }
    if (edge.y<.14) {
        ivec2 next = worldPrecipitation(cell+ivec2(0,f.y<.5 ? -1 : 1));
        if (next.x!=height || next.y!=1) support *= smoothstep(.012,next.x<height ? .14 : .08,edge.y);
    }
    return support;
}

float moisten(vec3 p,vec3 n,int id,uvec2 block,float cover,inout vec3 albedo,inout DryMaterial mat) {
    if (!terrestrial || id==0 || id==16 || id==15 || id==7 || n.y<-.01) return 0.;
    // The retained water film outlasts the last visible drops.
    float level = saturate(quality.wetness*wetnessLevel);
    if (level<=.001) return 0.;
    bool top = n.y>.65;
    ivec3 cell = ivec3(floor(p+n*(top ? -.025 : .025)));
    ivec2 hit = worldPrecipitation(cell.xz);
    if (hit.y!=1 || cell.y+(top ? 1 : 0)<hit.x) return 0.;
    if (cover<=0.) return 0.;
    float pore = mat.porosity;
    float wet = level*(1.65-.65*level)*cover*(top ? 1. : .33);
    float stain = wet;
    float pool = 0.;
    float edge = 0.;
    // Suppress reservoirs on undersides, partial models, grass and anything
    // below the first open cell. Exposed sides still darken when damp.
    bool paving = n.y>.998 && worldKind(block)==2u && abs(p.y-float(hit.x))<.03
               && id!=3 && id!=9 && id!=18 && id!=19 && id<32 && pore<.90;
    if (paving && quality.puddles>0.) {
        vec2 q = p.xz;
        float basin = pavingHollows(q).x;
        vec2 medium = pavingUV(mat2(1.625,-1.125,1.125,1.625),q);
        vec2 small = pavingUV(mat2(4.75,2.125,-2.125,4.75),q);
        float detail = cloudNoise(vec3(medium.x,31.,medium.y),512,false);
        float fine = cloudNoise(vec3(small.x,37.,small.y),512,false);
        float depth = dot(vec3(.55,.30,.15),vec3(basin,detail,fine))
                    - (.91-.436*level*quality.puddles+.113*pore+.118*pore*pore);
        // Full coverage changes little with distance. Soften only the contour
        // as its screen projection narrows toward the horizon.
        vec3 ray = p-eye;
        float dist2 = dot(ray,ray);
        float footprint = 2.*length(inverseVP[1].xyz)*dist2/(float(screen.y)*max(.25,abs(ray.y)));
        float width = .034+min(.14,.46*footprint);
        float fill = smoothstep(.10,.56,level)*cover;
        float support = poolSupport(p.xz,cell.xz,hit.x);
        pool = smoothstep(-width,width,depth)*fill*support;
        float damp = smoothstep(-.21,-.005,depth);
        stain *= .67+.43*damp;
        edge = 4.*pool*(1.-pool)*fill;
    }
    // Darkened pore walls and the wider damp halo outlast the specular
    // film. Do not multiply the conductor's F0 or the emitted radiance.
    float loss = min(.95,quality.rain_darkening*min(.71,(.19+.43*pore)*stain + .243*pool + .052*edge));
    albedo *= 1.-loss*(1.-mat.metallic);
    float dampCoat = wet*(.34-.24*pore);
    float film = mix(dampCoat,.996,pool);
    mat.f0 = filmFresnel(mat,film);
    float r = mat.roughness;
    float dampR = mix(r,min(r,.18+.31*pore*pore),dampCoat);
    // Calmer water after the rain. Keep a finite lobe for direct sunlight.
    float poolR = .108+.036*precipitationStrength+.06*pore*pore;
    mat.roughness = mix(dampR,min(dampR,poolR),pool);
    return film;
}

// The same receiver normal drives the finite-light highlights, the half-rate
// incident ray and the full-resolution Fresnel term. Slope events are taken
// from the precipitation pass, never generated from camera or frame noise.
vec3 pavingNormal(vec3 p,vec3 n,vec3 ns,float film) {
    vec3 normal = mix(ns,n,.86*film);
    if (film>.35 && n.y>.998) {
        vec3 ray = p-eye;
        float footprint = 2.*length(inverseVP[1].xyz)*dot(ray,ray)/(float(screen.y)*max(.25,abs(ray.y)));
        if (film<.964 && footprint<.12) {
            vec2 slope = pavingHollows(p.xz).yz;
            float rim = smoothstep(.35,.63,film)*(1.-smoothstep(.68,.964,film));
            // A shallow meniscus bends the reflected image near its edge.
            normal.xz += .027*rim*(1.-smoothstep(.025,.12,footprint))*slope;
        }
        if (precipitationStrength>.001 && footprint<.12)
            normal -= 1.38*smoothstep(.36,.92,film)*rainPatch(p,footprint,false)[2];
    }
    return normalize(normal);
}

// Keep the broad lobe on the damp substrate. Transfer its complement to
// resolved reflections only where the coating is optically continuous.
vec3 pavingSharp(vec4 integral,vec3 f0,float dist,float r,float film) {
    vec3 k = sharpFraction(integral,f0,dist,r);
    float broad = (1.-.55*smoothstep(.18,.43,r))*(1.-smoothstep(.44,.53,r));
    return k*quality.gloss_reflections*mix(1.,broad,smoothstep(.01,.19,film));
}

#endif
