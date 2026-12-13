#ifndef RAIN_RIPPLE_GLSL
#define RAIN_RIPPLE_GLSL

layout(binding=77) uniform usampler2D slopeTexture;

vec2 signedPair(uint code) {
    int x = bitfieldExtract(int(code),0,16);
    int y = int(code-uint(x))>>16;
    return vec2(x,y);
}

vec2 bilinearSlope(ivec2 q,vec2 f,out vec2 dx,out vec2 dz) {
    vec2 a = signedPair(texelFetch(slopeTexture,q,0).x);
    vec2 b = signedPair(texelFetch(slopeTexture,q+ivec2(1,0),0).x);
    vec2 c = signedPair(texelFetch(slopeTexture,q+ivec2(0,1),0).x);
    vec2 d = signedPair(texelFetch(slopeTexture,q+ivec2(1),0).x);
    dx = mix(b-a,d-c,f.y)*32.;
    dz = mix(c-a,d-b,f.x)*32.;
    return mix(mix(a,b,f.x),mix(c,d,f.x),f.y);
}

// Same differential layout as the continuous wind-wave bands. Never
// mix two stacked surfaces that share a column but have different roofs.
mat3 rainPatch(vec3 p,float footprint,bool motion) {
    if (weatherRadius==0 || splashLevel==0 || footprint>=.12) return mat3(0.);
    vec2 xz = p.xz-floor(eye.xz);
    float d = length(xz);
    if (d>=7.8) return mat3(0.);
    ivec2 hit = rainColumn(ivec2(floor(p.xz)));
    if (hit.y!=1 || abs(p.y-float(hit.x))>.75) return mat3(0.);
    float weight = (1.-smoothstep(6.,7.8,d))*(1.-smoothstep(.025,.12,footprint));
    vec2 pos = xz*32.+255.5;
    ivec2 q = ivec2(floor(pos));
    vec2 dx,dz;
    vec2 slope = bilinearSlope(q,fract(pos),dx,dz);
    vec2 velocity = vec2(0.);
    if (motion) {
        vec2 a,b;
        velocity = 16.*bilinearSlope(q+ivec2(0,512),fract(pos),a,b);
    }
    return mat3(vec3(dx.x,velocity.x,dx.y),vec3(dz.x,velocity.y,dz.y),vec3(slope.x,0.,slope.y))*(weight/16384.);
}

// Damp paving supports weaker rings than a free water surface.
vec3 coatedNormal(vec3 p,vec3 n,vec3 ns,float film) {
    vec3 normal = mix(ns,n,.62*film);
    if (film>.32 && n.y>.98) {
        float footprint = length(inverseVP[1].xyz)*2.*length(p-eye)/float(screen.y);
        normal -= .38*smoothstep(.32,1.,film)*rainPatch(p,footprint,false)[2];
    }
    return normalize(normal);
}
#endif
