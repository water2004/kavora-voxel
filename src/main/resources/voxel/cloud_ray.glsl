struct HaloRay {
    vec4 depth;
    vec4 medium;
};

float crossing(float tau, float scale) {
    float x = scale*tau;
    // Mean optical depth, conditional on a collision before the exit.
    // The exp form loses precision when two nearly equal depths coincide.
    if (x < .25) return tau*(.5-x*(1./12.-x*x/720.));
    if (x >= 10.) return 1./scale;
    return (1.-x/(exp(x)-1.))/scale;
}

HaloRay profile(vec3 ray,out vec4 angles) {
    angles=vec4(0.);
    HaloRay empty = HaloRay(vec4(0.),vec4(0.));
    vec3 origin = cloudOrigin();
    float curvature = max(1e-9,(1.-ray.y*ray.y)/(2.*6371000.));
    vec2 limits = cloudLimits(origin.y,ray.y,curvature,CLOUD_EXTENT,CLOUD_RANGE);
    if (limits.y <= limits.x || skyScale.x < 0.) return empty;
    vec2 threshold = cloudThreshold(weather);
    const float ratio = exp2(CLOUD_STEP);
    const int limit = 2+int(ceil(log2(1.+CLOUD_RANGE/CLOUD_BIAS)/CLOUD_STEP));
    const vec4 scales = vec4(4.,1.,.25,.125);
    vec3 light = solar.y < -.07 ? -solar : solar;
    float c = clamp(dot(ray,light),-1.,1.);
    angles = vec4(c,ray.y,light.y,log(1.+phaseLookup(c,false,true)));
    vec4 depth = vec4(0.);
    float first = firstCloudShell(limits.x);
    float total = 0., lightT = 0.;
    int next = 0;
    for (int sweep=0; sweep<2; sweep++) {
        float shell = first, accum = 0.;
        float goal = crossing(total,scales[0]);
        for (int i=0; i<limit; i++) {
            float front = shell-CLOUD_BIAS;
            if (front >= limits.y) break;
            shell *= ratio;
            float a = max(front,limits.x);
            float b = min(shell-CLOUD_BIAS,limits.y);
            float t = .5*(a+b), ds = max(0.,b-a);
            vec3 p = origin+t*ray;
            p.y += t*t*curvature;
            float footprint;
            vec2 column;
            float rho = cloudCell(p,ray,ds,threshold,footprint,column);
            if (rho < .00002 || ds == 0.) continue;
            float dtau = ds*CLOUD_EXTINCTION*rho;
            if (sweep == 0) {
                accum += dtau;
                if (accum > 20.) break;
                continue;
            }
            while (accum+dtau >= goal) {
                float at = a+ds*clamp((goal-accum)/dtau,0.,1.);
                depth[next] = next == 0 ? at : max(depth[next-1],at);
                if (next == 0) {
                    vec3 x = origin+at*ray;
                    x.y += at*at*curvature;
                    lightT = exp(-cloudBeamDepth(x,rho,light,threshold,footprint));
                }
                if (++next == 4)
                    return HaloRay(depth,vec4(total,cloudAsymmetry(false),lightT,1.));
                goal = crossing(total,scales[next]);
            }
            accum += dtau;
        }
        if (accum <= 0.) return empty;
        total = accum;
    }
    return empty;
}

#include "ice_profile.glsl"
