#include "cloud_model.glsl"

// Conservative two-stream slab. x is transport depth from the top, t
// the full depth, m the quadrature cosine. Direct light is a separate
// source. The difference of the two diffuse fluxes at x is
// mu*(1-exp(-x/mu)) - reflected, with no diffuse illumination at either end.
const float STREAM_M = .577350269;
float reflectedBeam(float t,float mu,float forward) {
    return mu*(t+(1.-exp(-t/mu))*(2.*STREAM_M*(1.-forward)-mu))/(2.*STREAM_M+t);
}

// Conditional radiance per unit direct irradiance, and probability of
// escaping through the upper hemisphere. The other boundary has weight 1-p.
vec2 twoStream(vec2 column,float tau,float phase,float view,bool ice) {
    float g=cloudAsymmetry(ice);
    float mu=max(.001,cloudLightY());
    float x=(1.-g)*column.x, t=x+(1.-g)*column.y;
    float forward=.5+.5*g*mu;
    float reflected=reflectedBeam(t,mu,forward);
    float scattered=mu*(1.-exp(-x/mu));
    float down=(reflected-mu)*x/(2.*STREAM_M)+(forward+mu/(2.*STREAM_M))*scattered;
    float up=down+reflected-scattered;
    float fromAbove=.5+.5*g*view;
    float sky=(t-x+2.*STREAM_M*fromAbove)/(t+2.*STREAM_M);
    // A horizontal slab overestimates the escape path near a cloud
    // flank. Correct the diffuse shadow with the actual slanted beam.
    float escape=exp(-tau*max(.05,1.-g));
    float slab=exp(-x/mu);
    float diffuse=max(0.,mix(up,down,fromAbove))/AIR_PI;
    if (!ice) diffuse*=1.+.72*(escape-slab);
    return vec2(phase*exp(-tau)+diffuse,sky);
}

// The two incident fields share one conservative ground closure. Repeated
// reflections between the lower boundary and the slab form a geometric sum.
vec3 cloudSource(vec2 column,bool ice,vec3 upper,vec3 beam,vec2 response) {
    const vec3 albedo=vec3(.198,.179,.134);
    float g=cloudAsymmetry(ice);
    float mu=max(.001,cloudLightY());
    float t=(1.-g)*(column.x+column.y);
    float transmission=2.*STREAM_M/(2.*STREAM_M+t);
    float flux=mu-reflectedBeam(t,mu,.5+.5*g*mu);
    vec3 ground=albedo*(transmission*upper+(flux/AIR_PI)*beam)/(1.-albedo*(1.-transmission));
    return mix(ground,upper,response.y)+beam*(response.x/(1.+.065*response.x));
}

#ifdef CLOUD_PREDICTION
layout(std430,binding=100) readonly buffer CloudResponse { uint layerMask; uint response[]; };

vec2 responseAt(ivec2 p,int layer,ivec2 size) {
    ivec2 q=clamp(p,ivec2(0),size-1);
    return unpackHalf2x16(response[(12+layer)*size.x*size.y+q.y*size.x+q.x]);
}

vec2 predictedSource(int layer) {
#ifdef CLOUD_MAP
    ivec2 p=ivec2(gl_GlobalInvocationID.xy);
    int stride=(packFlags>>1)&7;
    p.y=p.y*stride+(frameNumber&(stride-1));
    return responseAt(p,layer,imageSize(environmentImage));
#else
    ivec2 size=imageSize(volumeImage);
    vec2 pixel=vec2(gl_GlobalInvocationID.xy)+jitterPixels.xy*vec2(size)/vec2(screen);
    ivec2 p=ivec2(floor(pixel));
    vec2 f=fract(pixel);
    return mix(mix(responseAt(p,layer,size),responseAt(p+ivec2(1,0),layer,size),f.x),
               mix(responseAt(p+ivec2(0,1),layer,size),responseAt(p+1,layer,size),f.x),f.y);
#endif
}
#endif
