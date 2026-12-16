// A thin ice layer, high enough to remain sunlit after the lower deck
// enters the planet shadow. The beam and geometry use the same altitude.
const float ICE_KM = 8.181;
const float ICE_TILT = .012;

#ifdef BAKE_CIRRUS
// Spare skyView border, no additional texture or sampler. Two side samples
// resolve the local sun elevation change across the visible cap at dusk.
void iceBeams(uint i,float sy,float rain) {
    if (i<9u || i>12u) return;
    bool moon = i==12u;
    float mu = moon ? -sy : clamp(sy+(float(i)-10.)*ICE_TILT,-1.,1.);
    vec3 flux = moon ? FLUX_M*smoothstep(.07,.14,-sy) : FLUX_S;
    imageStore(skyViewOut,ivec2(i,0),vec4(flux*beamAt(ICE_KM,mu,rain),1.));
}
#else

void addCirrus(vec3 ray,inout vec4 sky,inout float invDepth) {
    const float thickness = 1000.;
    const float base = 63.+1000.*ICE_KM-.5*thickness;
    const float reach = 24000.;
    float y = positionTime.y-base;
    bool front = y>0. && ray.y<0.;
    float behind = front ? 1. : sky.a;
    float amount = 1.-smoothstep(.24,.94,weather);
    if (amount<=0. || behind<.001) return;

    float curve = max(1e-9,(1.-ray.y*ray.y)/(2.*6371000.));
    vec2 limits = cloudLimits(y,ray.y,curve,thickness,reach);
    float lengthInIce = limits.y-limits.x;
    if (lengthInIce<=0.) return;
    float t = limits.x+.5*lengthInIce;
    float ds = lengthInIce/12.;
    float footprint = max(.45*ds,.00142*t/max(.10,abs(ray.y)));
    float total = 0.;
    for (int i=0;i<12;i++) {
        float s = limits.x+(float(i)+.5)*ds;
        float z = y+s*(ray.y+curve*s);
        if (z>0. && z<thickness) total += iceDensity(ray.xz*s,footprint);
    }
    float tau = .02*total*ds*amount*(1.-smoothstep(.72*reach,reach,t));
    if (tau<.00001) return;

    float c = clamp(dot(ray,solar),-1.,1.);
    float angle = clamp(t*c/(6371000.*ICE_TILT),-1.,1.);
    vec3 sun = mix(airLight(10),airLight(angle<0. ? 9 : 11),abs(angle));
    vec3 moon = airLight(12);
    bool lunar = solar.y<-.07;
    vec3 upper = airLight(4);
    upper = mix(upper,vec3(luminance(upper)),.42);
    float h = saturate((y+t*(ray.y+curve*t))/thickness);
    float vertical = tau*thickness/max(lengthInIce,1.);
    vec2 column=vertical*vec2(1.-h,h);
#ifdef CLOUD_PREDICTION
    vec2 response=predictedSource(1);
#else
    float slant=column.x/max(.055,cloudLightY());
    float phase=phaseLookup(lunar ? -c : c,true,true);
    vec2 response=twoStream(column,slant,phase,ray.y,true);
#endif
    vec3 source=cloudSource(column,true,upper,lunar ? moon : sun,response);

    // Only replace the sky radiance originating above the ice layer.
    // Most of the solar aureole comes from lower-altitude aerosols.
    float upperFraction = .382*(1.-.89*exp(-13.*(1.-abs(c))));
    vec3 removed = front ? sky.rgb : upperFraction*skyAir(ray,solar,weather);
    float opacity = 1.-exp(-tau);
    float visibility = exp(-t*(.000018+.000042*weather));
    sky.rgb += behind*opacity*visibility*(source-removed);
    sky.a *= 1.-opacity;
    if (front) invDepth *= 1.-opacity;
    invDepth += behind*opacity/max(1.,t);
}

vec4 layeredSky(vec3 ray,bool reflection,out float invDepth) {
    float t;
    vec4 sky = cloudySky(ray,solar,weather,t);
    invDepth = t>0. ? (1.-sky.a)/max(.1,t) : 0.;
    if (skyScale.x>=0.) addCirrus(ray,sky,invDepth);
    if (!reflection && dot(ray,solar)<-.9995) {
        float night = (1.-smoothstep(-.21,-.055,solar.y))*smoothstep(0.,.19,ray.y);
        sky.rgb -= sky.a*night*moonTint()*vec3(.68,.65,.60)*cloudNoise(ray*118.,512,true)
                 * (1.-weather)*(1.-weather);
    }
    return sky;
}
#endif
