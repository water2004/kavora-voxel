#include "shelf.glsl"

struct ScreenLine {
    vec3 start;
    vec3 delta;
    float lengthPx;
    float reach;
    float w;
};

// Perspective divides map a ray to a straight NDC segment. Parameterize it
// by the dominant pixel component, keeping reverse Z affine along the line.
// Advance to tile boundaries only when the complete interval lies in front.
ScreenLine screenLine(vec3 pos,vec3 d,bool transmission) {
    vec4 a = vp*vec4(pos,1.);
    vec4 b = vp*vec4(d,0.);
    float reach = min(transmission ? 24. : 192., (a.w-.06)/max(.00001,-b.w));
    if (reach<.08) return ScreenLine(vec3(0.),vec3(0.),0.,0.,0.);
    vec4 end = a+reach*b;
    vec3 start = a.xyz/a.w;
    vec3 delta = end.xyz/end.w-start;
    start.xy = (.5+.5*start.xy)*screen;
    delta.xy *= .5*screen;
    float lengthPx = max(abs(delta.x),abs(delta.y));
    return ScreenLine(start,delta,lengthPx,reach,a.w);
}

// A zero address is a miss. Keep the exact depth texel, including at the
// viewport edges, so the consumer never has to quantize UVs or distances.
uint screenAddress(ivec2 p) {
    return 1u+uint(p.y)*uint(screen.x)+uint(p.x);
}

uint screenCrossing(ScreenLine line,vec3 pos,vec3 d,bool transmission) {
    if (line.reach==0.) return 0u;
    vec3 start=line.start, delta=line.delta;
    float lengthPx=line.lengthPx;
    if (lengthPx<1.) {
        if (!transmission || any(lessThan(start.xy,vec2(0.))) ||
                any(greaterThanEqual(start.xy,vec2(screen)))) return 0u;
        return screenAddress(ivec2(start.xy));
    }
    delta /= lengthPx;
    vec2 advance = step(vec2(0.),delta.xy);
    vec2 inv = (advance*2.-1.)/max(abs(delta.xy),vec2(1e-6));
    float t = .65;
    int lod = 5;
    for (int i=0;i<(int(transmission ? quality.refraction_steps : quality.reflection_steps));i++) {
        vec3 cur = start+t*delta;
        if (t>=lengthPx || any(lessThan(cur.xy,vec2(0.))) || any(greaterThanEqual(cur.xy,vec2(screen)))) break;
        ivec2 tile = ivec2(cur.xy)>>lod;
        vec2 exitAt = ((vec2(tile)+advance)*float(1<<lod)-start.xy)*inv;
        float finish = min(lengthPx,min(exitAt.x,exitAt.y));
        float closest = lod==0 ? texelFetch(solidDepth,tile,0).r : texelFetch(hierarchyTex,tile+shelf(lod),0).r;
        float zFar = min(cur.z,start.z+finish*delta.z);
        if (closest<=zFar) {
            t = max(t,finish)+.004;
            lod = min(8,lod+1);
            continue;
        }
        if (lod>0) {
            lod--;
            continue;
        }
        if (t<4.) {
            vec3 hit = reconstruct(pixelUv(tile),closest);
            if (dot(hit-pos,d)<.055) {
                t = max(t,finish)+.004;
                continue;
            }
        }
        return screenAddress(tile);
    }
    return 0u;
}
