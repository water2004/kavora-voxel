layout(binding=69) uniform sampler3D cloudBodyTex;
layout(binding=71) uniform sampler2D cloudWeatherTex;

const float CLOUD_EXTINCTION = .023;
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
    return CloudFlow(rain,2.*mod(seconds,1024.),mod(seconds,512.));
}

// Each band has a nominal spatial period of 512, 256, 128 or 64 m.
// Filter the threshold as well as the amplitude at long distances.
float cloudDensity(vec3 p, CloudFlow flow, float footprint, out vec2 column) {
    column = vec2(0.);
    if (p.y<=0. || p.y>=CLOUD_EXTENT) return 0.;
    vec2 plane = p.xz-p.y*vec2(.27,.095);
    vec4 field = textureLod(cloudWeatherTex,plane/32768.,0.);
    float water = field.x+.39*flow.rain;
    float group = smoothstep(.46,.684,water);
    float tower = clamp(.81*field.y+.41*field.x-.10,.0,1.);
    if (group<=0.) return 0.;
    float extent = CLOUD_EXTENT*(.225+.775*tower*tower)*(.44+.56*group);
    float h = p.y/extent;
    float shape = min(water,.83)-.544-h*(.014+.33*h)+.055*(1.-smoothstep(.05,.35,h));
    float support = smoothstep(-.26,-.07,shape);
    if (h>=1. || support<=0.) return 0.;

    vec3 u = p;
    u.xz = plane+178.*field.zw;
    u.y += 58.*field.z+dot(p.xz,vec2(.1875,-.15625))-flow.lift;
    vec4 body = textureLod(cloudBodyTex,u/2048.,0.)-.5;
    vec4 band = 1.-smoothstep(vec4(126.,63.,32.,16.),vec4(416.,208.,104.,52.),vec4(footprint));
    vec4 w = vec4(.22,.32,.27,.19);
    float billow = dot(w*band,body);
    float turbulence = .36+.89*smoothstep(.08,.56,h);
    shape += turbulence*billow;
    if (footprint<94. && abs(shape-.05)<.23) {
        vec3 fine = u+body.xyz*64.;
        fine.xy += flow.eddy*vec2(-1.,1.);
        vec4 detail = textureLod(cloudBodyTex,fine/512.,0.)-.5;
        vec4 small = 1.-smoothstep(vec4(36.,18.,9.,4.5),vec4(94.,51.,28.,14.),vec4(footprint));
        float edge = 1.-smoothstep(.065,.23,abs(shape-.05));
        shape += edge*dot(detail*small,vec4(.258,.171,.106,.067));
    }
    // Match the width of the condensation transition to the variance
    // omitted by the filter. Preserves fractional coverage at the horizon.
    float missed = dot(w*w,1.-band*band);
    float variance = .256*turbulence*turbulence*missed+.021*smoothstep(9.,80.,footprint);
    float softness = .5*(sqrt(.133*.133+variance)-.086);
    float surface = smoothstep(-softness,.086+softness,shape);
    float shoulder = smoothstep(0.,.106,h)*(1.-smoothstep(.84,1.,h));
    float rho = group*surface*support*shoulder*(.32+.68*smoothstep(.03,.31,h));
    // Integrate the local weather profile in expectation over billow noise.
    // xy are optical depths above and below this sample, respectively.
    float m = min(water,.83)-.46;
    float total = CLOUD_EXTINCTION*extent*group*(.0393+m*(.608+2.314*m)+.086*rho);
    float below = clamp((h+.0223-.289*m)/(.421+.946*m),0.,1.);
    column = total*vec2(1.-below,below);
    return rho;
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
const float CLOUD_PITCH = 8.;
mat2x3 cloudPlane(vec3 light) {
    vec3 z = abs(light.z)<.98 ? vec3(0,0,1) : vec3(1,0,0);
    vec3 u = normalize(cross(light,z));
    return mat2x3(u,cross(light,u));
}
