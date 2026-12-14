// A slow orbit and axial precession. The gas giant is closer than
// the lensed sky. At conjunction it can occult part of the main light.
const float RADIUS = .626;

// Interval coverage suppresses an unstable infinity of stripes towards the
// ring plane. The same extinction profile casts a soft shadow on the globe.
float ringDensity(float r,float span) {
    float w = clamp(span,.004,.35);
    float main = smoothstep(1.13-w,1.19+w,r)*(1.-smoothstep(2.62-w,2.78+w,r));
    float gap = smoothstep(1.67-w,1.72+w,r)*(1.-smoothstep(1.8-w,1.83+w,r));
    float r0 = cloudNoise(vec3(r*6.,0.,77.),256,false);
    float r1 = cloudNoise(vec3(r*33.,0.,51.),256,false)-.5;
    float r2 = cloudNoise(vec3(r*145.,0.,19.),512,false)-.5;
    float depth = mix(r0,.5,smoothstep(.05,.22,w));
    depth += .62*r1*(1.-smoothstep(.009,.04,w));
    depth += .42*r2*(1.-smoothstep(.001,.012,w));
    return .302*main*(1.-.94*gap)*max(.024,.06+depth*depth*.69);
}

void planetFrame(out vec3 centre,out vec3 north) {
    float azimuth = (6.28318531/1024.)*mod(secondsNow,1024.);
    vec3 radial = vec3(sin(azimuth),0.,cos(azimuth));
    vec3 up = vec3(0.,1.,0.);
    centre = normalize(radial+up*(-.132+.036*sin(2.*azimuth)));
    north = normalize(up+.138*cross(up,radial)+(.103-.24*radial.z)*radial);
}

vec3 satellite(vec3 d,vec3 light,float footprint,vec3 behind) {
    vec3 centre, north;
    planetFrame(centre,north);
    float forward = saturate(dot(centre,light));
    float a = dot(d,centre);
    float h = RADIUS*RADIUS+a*a-1.;
    float near = 4.;
    if (a>0. && h>-.044) {
        float t = a-sqrt(max(0.,h));
        vec3 n = normalize(t*d-centre);
        float limb = saturate(dot(-d,n));
        float mu = dot(n,light);
        float lat = dot(north,n);
        float weight = smoothstep(-footprint,footprint,h);
        vec3 p = (t*d-centre)/RADIUS;
        float warp = textureLod(cloudBodyTex,p*.41,0.).x-.5;
        float band = cloudNoise(vec3(lat*25.+warp,1.,7.),256,false);
        vec3 albedo = mix(vec3(.55,.3,.24),vec3(.97,.78,.61),band);
        float shadow = 1.;
        float nl = dot(north,light);
        if (nl*lat<0. && abs(nl)>.0001) {
            float dist = -lat/nl;
            float tau = ringDensity(length(n+light*dist),dist*.054);
            shadow = exp(-tau/abs(nl));
        }
        vec3 ambient = vec3(.00032,.00021,.00083)*(.7+band*band);
        float sun = .024*shadow*max(0.,mu)/(.27+limb+abs(mu));
        vec3 color = ambient+albedo*sun;
        color += vec3(.017,.015,.019)*exp(-limb*4.)*smoothstep(-.23,.65,mu);
        behind = mix(behind,color,weight);
        float scale = max(.0026,footprint);
        float halo = exp(-abs(h)/scale)*(.0026/scale);
        // Grazing column of the upper atmosphere. Backlight is mostly
        // forward-scattered at conjunction, leaving a fine coloured rim.
        float hot = smoothstep(.65,.98,forward);
        float phase = exp(-9.*max(0.,1.-dot(d,light)));
        vec3 lighting = vec3(.14,.093,.057)*phase + vec3(.008,.006,.025)*hot;
        behind += vec3(.019,.017,.043)*halo*(.36+2.5*saturate(mu));
        behind += lighting*(halo+.18*exp(-108.*abs(h)));
        behind += .17*exp(-140.*abs(h))*min(behind,vec3(.44));
        if (h>0.) near = t;
    }
    // Clip a thin, finite layer to the visible segment. Even when
    // crossing the ring plane there is a continuous visible fraction.
    const float halfH = .0031;
    float u = dot(north,d);
    float slope = max(.00001,abs(u));
    float centreT = dot(north,centre)*(u<0. ? -1. : 1.)/slope;
    float begin = max(0.,centreT-halfH/slope);
    float end = min(near,centreT+halfH/slope);
    if (end<=begin) return behind;
    float t = .5*(begin+end);
    vec3 p = (t*d-centre)/RADIUS;
    float r = length(p);
    if (r<1.02 || r>3.14) return behind;
    float span = (t*footprint/slope+.087*(end-begin))/RADIUS;
    float fraction = min(1.,(end-begin)*slope/(2.*halfH));
    float depth = ringDensity(r,span)*fraction;
    float tau = depth/max(.031,slope);
    float z = min(0.,dot(p,light));
    float shadow = smoothstep(.85,1.15,length(p-z*light));
    // Integrate exp(-distance to the light - distance to the eye)
    // along the slant path through a homogeneous slab. Transmission
    // has a removable singularity at matching incident and exit angles.
    float nl = dot(north,light);
    float i = max(.02,abs(nl)), v = max(.031,slope);
    float T = exp(-tau), S = exp(-depth/i);
    float L = i/(i+v)*(1.-S*T);
    if (u*nl>0.)
        L = abs(i-v)<.002 ? tau*T : (S-T)*i/(i-v);
    float mu = 1.-clamp(dot(d,light),-1.,1.);
    float phase = .48+.083*pow(.054+mu,-1.32);
    vec3 dust = vec3(.163,.125,.098)*phase*(.012+.988*shadow);
    return behind*T+dust*(L+.066*(1.-T))+
        vec3(.018,.007,.014)*(1.-T)*(1.-shadow);
}
