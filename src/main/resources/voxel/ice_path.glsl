// The primary shell is exactly the 12 intervals in addCirrus. Secondary
// collisions use the frozen grid at the underlying material resolution.
const float iceThickness=1000.;
const float iceExtinction=.02;
vec3 iceOrigin() { return vec3(0.,positionTime.y-(63.+8181.-.5*iceThickness),0.); }

float iceIntervals(vec3 ray, out vec4 bins[12], out int count) {
    count=0;
    float y=iceOrigin().y;
    float curve=max(1e-9,(1.-ray.y*ray.y)/(2.*6371000.));
    vec2 limits=cloudLimits(y,ray.y,curve,iceThickness,CLOUD_RANGE);
    float ds=(limits.y-limits.x)/12.;
    if(ds<=0.) return 0.;
    float t=.5*(limits.x+limits.y);
    float footprint=max(.45*ds,.00142*t/max(.10,abs(ray.y)));
    float amount=(1.-smoothstep(.24,.94,weather))*(1.-smoothstep(.72*CLOUD_RANGE,CLOUD_RANGE,t));
    float total=0.;
    for(int i=0;i<12;++i) {
        float a=limits.x+float(i)*ds;
        float s=a+.5*ds, z=y+s*(ray.y+curve*s);
        if(z<=0. || z>=iceThickness) continue;
        float mass=ds*iceExtinction*iceDensity(ray.xz*s,footprint)*amount;
        if(mass<=0.) continue;
        bins[count++]=vec4(total,total+mass,a,ds/mass);
        total+=mass;
    }
    return total;
}
