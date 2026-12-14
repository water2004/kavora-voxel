layout(binding=69) uniform sampler3D cloudBodyTex;
layout(binding=71) uniform sampler2D cloudWeatherTex;
layout(binding=91) uniform sampler3D cloudShapeTex;

const float CLOUD_EXTINCTION = .018;
const float CLOUD_BIAS = 470.;
const float CLOUD_STEP = .024;
const float CLOUD_RANGE = 24000.;

// The game supplies both XZ and seconds modulo 65536. Every phase is periodic
// over that interval, even when crossing negative block coordinates.
vec3 cloudOrigin(vec3 camera, float seconds) {
    vec2 p = camera.xz-CLOUD_WIND*seconds;
    p = mod(p+32768.,65536.)-32768.;
    return vec3(p.x,camera.y-CLOUD_BASE,p.y);
}

// Updraft and erosion scroll at different velocities relative to the
// weather map. Modulo reductions span exact multiples of each texture.
struct CloudFlow {
    float rain;
    float lift;
    float eddy;
};
CloudFlow cloudFlow(float seconds,float rain) {
    return CloudFlow(rain,2.*mod(seconds,2048.),mod(seconds,512.));
}

// Weather-driven cumulus and stratocumulus share a coarse signed volume.
// Keep the high-frequency animation in physical space. Its contribution
// is strongest in torn fragments, not across every sunlit surface.
vec4 cloudEnvelope(vec3 p) {
    float pad = .5/float(textureSize(cloudShapeTex,0).z);
    vec2 uv = (p.xz-vec2(.17,.066)*p.y)/CLOUD_PERIOD;
    float h = clamp(p.y/CLOUD_EXTENT,pad,1.-pad);
    return textureLod(cloudShapeTex,vec3(uv,h),0.);
}

float cloudDensity(vec3 p, CloudFlow flow, float footprint, out vec2 column) {
    column = vec2(0.);
    if (p.y<=0. || p.y>=CLOUD_EXTENT) return 0.;
    vec4 shape = cloudEnvelope(p);
    float distance = (shape.r-.5)*448.;
    float wetTop = CLOUD_EXTENT*shape.a;
    // As rain sets in a continuous lower sheet fills in between towers.
    float sheet = min(wetTop-p.y,440.*flow.rain-260.);
    float mass = max(distance,sheet);
    if (mass<=-218.) return 0.;

    vec3 u = p;
    u.y += dot(p.xz,vec2(.125,-.0625))-flow.lift;
    vec4 shear = textureLod(cloudBodyTex,u/4096.,0.)-.5;
    u += 233.*shear.yzw;
    vec4 body = textureLod(cloudBodyTex,u/2048.,0.)-.5;
    vec4 bands = 1.-smoothstep(vec4(126.,63.,32.,16.),vec4(416.,208.,104.,52.),vec4(footprint));
    float broad = dot(body*bands,vec4(164.,102.,69.,42.))+dot(shear.xy,vec2(123.,-81.))-13.;
    float fringe = 1.-smoothstep(16.,116.,abs(mass+broad));
    float turbulence = mix(.67,1.40,smoothstep(-.26,.25,shear.z-shear.y));
    float edge = mass+broad;
    if (fringe>0. && footprint<126.) {
        vec3 v = p+68.*body.xyz;
        v.xy += flow.eddy*vec2(-2.,2.);
        vec4 noise = textureLod(cloudBodyTex,v/512.,0.)-.5;
        vec4 small = 1.-smoothstep(vec4(35.,18.,9.,4.5),vec4(102.,55.,29.,15.),vec4(footprint));
        edge += fringe*turbulence*dot(noise*small,vec4(82.,49.,29.,16.));
    }
    // The soft outer shell is optically thin. Fade the condensation base
    // independently, so shallow clouds do not have a cut-out underside.
    float width = sqrt(24.*24.+min(10000.,.48*footprint*footprint));
    float base = p.y+min(0.,.35*broad-15.+53.*shear.x+76.*flow.rain*body.y);
    float liquid = smoothstep(0.,86.,base)*(.47+.53*smoothstep(0.,170.,base));
    float surface = smoothstep(-width,1.28*width,edge);
    float rho = liquid*surface*(.58+.42*surface)*(1.-smoothstep(.89,1.,p.y/CLOUD_EXTENT));
    // The vertical integrals are for the fair-weather envelope. Where the
    // rain sheet dominates, extend the paths to its boundaries.
    vec2 paths = shape.gb*shape.gb*CLOUD_EXTENT;
    vec2 wet = max(vec2(wetTop-p.y,p.y-57.),vec2(0.));
    wet *= smoothstep(-75.,80.,sheet)*smoothstep(-90.,90.,wetTop-p.y);
    column = CLOUD_EXTINCTION*max(paths,wet);
    return rho*smoothstep(-218.,-140.,mass);
}

float cloudDensity(vec3 p, CloudFlow flow, float footprint) {
    vec2 unused;
    return cloudDensity(p,flow,footprint,unused);
}

// Fixed radial shells serve the visible deck and its projected transmittance.
float firstCloudShell(float nearT) {
    float first = floor(log2((nearT+CLOUD_BIAS)/CLOUD_BIAS)/CLOUD_STEP);
    return CLOUD_BIAS*exp2(first*CLOUD_STEP);
}

// On distant cells integrate two densities before shading. Move the light
// query to their centre of mass. A continuous split avoids concentric seams.
float cloudCell(inout vec3 p, vec3 d, float ds, CloudFlow flow, out float footprint, out vec2 column) {
    float split = smoothstep(47.,106.,ds);
    footprint = .65*ds*(1.-.5*split);
    vec3 offset = d*(.25*ds*split);
    float a = cloudDensity(p-offset,flow,footprint,column);
    if (split<=0.) return a;
    vec2 other;
    float b = cloudDensity(p+offset,flow,footprint,other);
    float inv = 1./max(a+b,1e-6);
    p += offset*((b-a)*inv);
    column = (column*a+other*b)*inv;
    return .5*(a+b);
}

float cloudCell(inout vec3 p, vec3 d, float ds, CloudFlow flow, out float footprint) {
    vec2 unused;
    return cloudCell(p,d,ds,flow,footprint,unused);
}

// Orthographic projection onto the light plane centred on the observer.
// Camera-relative coordinates preserve the 65536 m weather wrap.
mat2x3 cloudPlane(vec3 light) {
    vec3 z = abs(light.z)<.98 ? vec3(0,0,1) : vec3(1,0,0);
    vec3 u = normalize(cross(light,z));
    return mat2x3(u,cross(light,u));
}
