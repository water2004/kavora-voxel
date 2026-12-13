// Up to eight analytic sources plus the all-source diffuse transport in
// LocalLight. Use the representative world cell itself as the shadow endpoint.
int lightTile(vec3 p) {
    ivec3 t = clamp(ivec3(floor(p)),ivec3(0),extent-1)>>3;
    return 10*(t.x+16*(t.z+16*t.y));
}

float crowdCoverage(int tile,vec3 p) {
    uint mask = lights[tile+1];
    if (mask==0u) return 0.;
    if ((mask&8192u)!=0u) return 1.;
    vec3 local = fract(p*.125)*8.-4.;
    float dist2 = 64.;
    while (mask!=0u) {
        int i = findLSB(mask);
        mask &= mask-1u;
        vec3 delta = vec3(i%3,(i/9)%3,(i/3)%3)-1.;
        vec3 v = max(abs(local-8.*delta)-4.,vec3(0.));
        dist2 = min(dist2,dot(v,v));
    }
    return 1.-smoothstep(0.,25.,dist2);
}

vec3 lampRays(vec3 p,vec3 n,bool isotropic,int tile) {
    vec3 sum = vec3(0.);
    for (int i=0;i<8;i++) {
        uint encoded = lights[tile+2+i];
        if (encoded==0u) break;
        ivec3 cell = ivec3((uvec3(encoded)>>uvec3(0,14,7))&uvec3(127,63,127));
        uvec2 emitter = voxel(cell);
        float e = emission(emitter);
        float count = float(encoded>>20u);
        vec3 shift = vec3(.5,kind(emitter)==7u ? .65 : .5,.5);
        vec3 delta = vec3(cell)+shift-p;
        float r2 = dot(delta,delta);
        float radius = min(14.,4.+e*15.);
        float falloff = 1.-r2/(radius*radius);
        if (falloff<=0. || e<=0.) continue;
        vec3 d = delta*inversesqrt(max(.0001,r2));
        float factor = isotropic ? .25 : dot(n,d);
        if (factor<=.001) continue;
        Hit shadow = traceTo(p,d,26,true,cell);
        if (kind(shadow.data)!=0u) continue;
        float intensity = 5.8*e*e*sqrt(e)*sqrt(count)*falloff*falloff/(r2+.38*sqrt(count));
        sum += shadow.trans*pigment(emitter)*intensity*factor;
    }
    return sum;
}

vec3 localRadiance(vec3 p,vec3 n,vec3 estimate,float coverage) {
    if (coverage<=0.) return estimate;
    vec3 origin = p+.026*n;
    int tile = lightTile(origin);
    float detail = coverage*(1.-crowdCoverage(tile,origin));
    if (detail<=0.) return estimate;
    vec3 lit = lights[tile]!=0u ? lampRays(origin,n,false,tile) : vec3(0.);
    return mix(estimate,lit,detail);
}
