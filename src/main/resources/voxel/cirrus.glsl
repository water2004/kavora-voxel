// A thin ice layer, high enough to remain sunlit after the lower deck
// enters the planet shadow. The beam and geometry use the same altitude.
const float ICE_KM = 10.24;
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

// Two octaves of shear turn broad cells into curved, wind-aligned streaks.
// Both integer directions wrap at 65536 m, as do all the wind phases.
float iceDensity(vec2 p,float h,vec4 bands,float drift) {
    vec3 cell = textureLod(cloudBodyTex,vec3(p+vec2(.86,.29),.2+.006*h),0.).rgb-.5;
    float sheet = smoothstep(-.22,.19,dot(cell.xy,vec2(.8,.27)));
    float along = p.x+2.*p.y;
    float crosswind = p.y-2.*p.x+dot(cell,vec3(.167,.061,.0135));
    float u = along+.021*cell.z-.016*h;
    float v = 5.*(crosswind+.005*(h-.5)*(h-.5));
    vec3 q = vec3(u+.23,along+.18+.04*h+drift,v);
    vec4 streak = textureLod(cloudBodyTex,q,0.)-.5;
    float shape = dot(bands*streak,vec4(.325,.32,.27,.18));
    float fine = 0.;
    if (bands.w>0.) {
        vec2 uv = vec2(u+.27,v+dot(streak.xy,vec2(.11,.047)));
        vec2 wisps = textureLod(cloudWeatherTex,uv,0.).zw;
        fine = bands.w*dot(wisps,vec2(.196,.166));
    }
    float ice = smoothstep(.061,.751,.12+.26*sheet+1.34*shape+fine);
    return sheet*ice*ice;
}

// 72% HG with g=.67 and 28% diffuse, normalized per steradian.
float icePhase(float cosine) {
    float inv = inversesqrt(.1089+1.34*max(0.,1.-cosine));
    return .02228+.03158*inv*inv*inv;
}

void addCirrus(vec3 ray,inout vec4 sky,inout float invDepth) {
    const float thickness = 264.;
    const float base = 63.+1000.*ICE_KM-.5*thickness;
    const float reach = 76800.;
    float y = positionTime.y-base;
    bool front = y>0. && ray.y<0.;
    float behind = front ? 1. : sky.a;
    float amount = 1.-smoothstep(.24,.94,weather);
    if (amount<=0. || behind<.001) return;

    // Change units on both axes of the existing curved-shell solver.
    // Its vertical span becomes 264 m and its ray parameter spans 76.8 km.
    const float heightScale = CLOUD_EXTENT/thickness;
    // Near the layer the range must also clip the second grazing arc.
    // Otherwise crossing the base can switch a distant arc on in one frame.
    float outside = max(-y,y-thickness);
    float limit = mix(4096.,reach,smoothstep(0.,thickness,outside));
    float rangeScale = CLOUD_RANGE/limit;
    float curve = max(1e-9,(1.-ray.y*ray.y)/(2.*6371000.));
    vec2 limits = cloudLimits(y*heightScale,ray.y*(heightScale/rangeScale),
                             curve*(heightScale/(rangeScale*rangeScale)))/rangeScale;
    float lengthInIce = min(4096.,limits.y-limits.x);
    if (lengthInIce<=0.) return;
    float t = limits.x+.5*lengthInIce;
    float ds = lengthInIce*.25;
    // A grazing ray sees a long, foreshortened interval. Attenuate the
    // unresolved bands before integrating, identically for reflections.
    float footprint = max(.37*ds,.00142*t/max(.10,abs(ray.y)));
    vec4 bands = 1.-smoothstep(vec4(.13),vec4(.62),footprint*vec4(4.,8.,16.,32.)/7340.);
    vec2 origin = mod(positionTime.xz-vec2(8.,16.)*secondsNow+32768.,65536.)-32768.;
    float drift = fract(secondsNow/4096.);
    float total = 0.;
    for (int i=0;i<4;i++) {
        float s = limits.x+(float(i)+.5)*ds;
        float h = saturate((y+s*(ray.y+curve*s))/thickness);
        vec2 p = (origin+ray.xz*s)/65536.;
        total += iceDensity(p,h,bands,drift)*(6.*h*(1.-h));
    }
    float tau = (.196/thickness)*total*ds*amount*(1.-smoothstep(38200.,reach,t));
    if (tau<.00001) return;

    float c = clamp(dot(ray,solar),-1.,1.);
    float angle = clamp(t*c/(6371000.*ICE_TILT),-1.,1.);
    vec3 sun = mix(airLight(10),airLight(angle<0. ? 9 : 11),abs(angle));
    vec3 moon = airLight(12);
    vec3 direct = sun*icePhase(c)+moon*icePhase(-c);
    vec3 upper = airLight(4);
    vec3 fill = .53*mix(upper,vec3(luminance(upper)),.6)
              + .039*(sun*max(0.,solar.y)+moon*max(0.,-solar.y));
    float slant = tau*max(.05,abs(ray.y))/max(.055,abs(solar.y));
    vec3 source = fill+direct/(1.+.31*slant);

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
    vec4 sky = cloudySky(ray,solar,positionTime.xyz,secondsNow,weather,t);
    invDepth = t>0. ? (1.-sky.a)/max(.1,t) : 0.;
    addCirrus(ray,sky,invDepth);
    if (!reflection && dot(ray,solar)<-.9995) {
        float night = (1.-smoothstep(-.21,-.055,solar.y))*smoothstep(0.,.19,ray.y);
        sky.rgb -= sky.a*night*moonTint()*vec3(.68,.65,.60)*cloudNoise(ray*118.,512,true)
                 * (1.-weather)*(1.-weather);
    }
    return sky;
}
#endif
