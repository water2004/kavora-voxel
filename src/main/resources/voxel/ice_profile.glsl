#include "ice_path.glsl"
HaloRay iceProfile(vec3 ray,out vec4 angles) {
    angles=vec4(0.);
    vec4 bins[12];
    int count;
    float total=iceIntervals(ray,bins,count);
    if(total<.00001) return HaloRay(vec4(0.),vec4(0.));
    vec3 light=solar.y<-.07 ? -solar : solar;
    float c=clamp(dot(ray,light),-1.,1.);
    angles=vec4(c,ray.y,light.y,log(1.+phaseLookup(c,true,true)));
    vec4 depth;
    const vec4 scales=vec4(4.,1.,.25,.125);
    int j=0;
    for(int i=0;i<4;++i) {
        float goal=crossing(total,scales[i]);
        while(j+1<count && bins[j].y<goal) ++j;
        depth[i]=bins[j].z+max(0.,goal-bins[j].x)*bins[j].w;
    }
    float t=depth[0];
    vec3 x=iceOrigin()+ray*t;
    x.y+=max(1e-9,(1.-ray.y*ray.y)/(2.*6371000.))*t*t;
    float span=clamp((light.y<0. ? x.y : iceThickness-x.y)/max(.001,abs(light.y)),0.,CLOUD_RANGE);
    float tau=0.;
    for(int i=0;i<8;++i)
        tau+=iceDensity(x.xz+light.xz*(float(i)+.5)*span/8.,span/16.);
    tau*=iceExtinction*span/8.*(1.-smoothstep(.24,.94,weather));
    return HaloRay(depth,vec4(total,cloudAsymmetry(true),exp(-tau),1.));
}
