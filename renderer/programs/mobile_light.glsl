#include "actor_trace.glsl"
#ifdef RAY_SHADOWS
#include "ray_sun.glsl"
#endif

// The endpoint is a position in free space, not the centre of an opaque
// block. Clip to the actual light rather than stopping at the next grid face.
vec3 movingTransmittance(vec3 p,vec3 delta,bool hardware) {
    float dist=max(.0001,length(delta));
    vec3 d=delta/dist;
#ifdef RAY_SHADOWS
    if (hardware) return traceShadowSegment(p,d,dist).rgb;
#endif
    ivec3 blocker;
    Hit hit=traceTo(p,d,dist,true,ivec3(-1),blocker);
    return worldKind(hit.data)==0u ? transmission(hit) : vec3(0.);
}

vec3 movingVisibility(vec3 p,vec3 delta,vec3 d,float radius) {
    bool hardware=false;
#ifdef RAY_SHADOWS
    // Include partial water paths in the voxel integrator.
    hardware=worldKind(atPoint(p))!=3u && worldKind(atPoint(p+delta))!=3u;
#endif
    vec3 axis=abs(d.y)<.9 ? vec3(0.,1.,0.) : vec3(1.,0.,0.);
    vec3 a=normalize(cross(d,axis))*(.5*radius);
    vec3 b=cross(d,a);
    vec3 tr=vec3(0.);
    for (int i=0;i<4;i++) {
        vec3 sampleDelta=delta+((i&1)!=0 ? a : -a)+(i>=2 ? b : -b);
        tr+=movingTransmittance(p,sampleDelta,hardware);
    }
    return tr*.25;
}

// Probes need one finite segment and an incident first moment. Primary
// surfaces integrate the source footprint and its specular lobe directly.
vec3 movingLight(vec3 p,vec3 n,bool probe,Highlight h,inout vec3 specular,inout vec3 first) {
    vec3 sum=vec3(0.);
    if (!hasMovingLights || quality.held_light==0.) return sum;
    uvec2 span=movingRange(p);
    for (uint i=span.x;i<span.y;i++) {
        uint at=movingData.words[i];
        vec4 lamp=movingRecord(at);
        if (lamp.w<=0.) continue;
        vec3 delta=lamp.xyz-p;
        float r2=dot(delta,delta);
        float intensity=lampIntensity(lamp.w,r2);
        if (intensity<=0.) continue;
        vec3 d=delta*inversesqrt(max(.000001,r2));
        float factor=probe ? .25 : dot(n,d);
        if (factor<=0.) continue;
        vec4 power=movingRecord(at+4);
        vec3 trans=probe ? movingTransmittance(p,delta,false) : movingVisibility(p,delta,d,power.w);
        if (any(greaterThan(trans,vec3(0.)))) trans*=actorLight(p,delta,d,power.w,true);
        vec3 source=quality.held_light*power.rgb*intensity*trans;
        sum+=source*factor;
        if (probe) first+=d*(luminance(source)*factor);
        if (h.alpha2>0.) specular+=source*max(0.,dot(h.normal,d))*ggx(h,d,power.w*power.w/(r2+power.w*power.w));
    }
    return sum;
}
