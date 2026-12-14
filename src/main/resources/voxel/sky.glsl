#include "atmosphere.glsl"

// Four lattice corners at once. Keep world XZ and wind periodic over 65536 m.
vec4 cloudHash(ivec3 cell, int period) {
    uvec4 x = uvec4(cell.x + ivec4(0, 1, 0, 1)) & uint(period - 1);
    uvec4 z = uvec4(cell.z + ivec4(0, 0, 1, 1)) & uint(period - 1);
    uvec4 n = x * 0x73b48d13u ^ z * 0x8da6b343u ^ uint(cell.y) * 0xd8163841u;
    n = (n ^ (n >> 16)) * 0x7feb352du;
    return vec4(n ^ (n >> 13)) * (1.0 / 4294967296.0);
}

float cloudNoise(vec3 p, int period, bool volume) {
    ivec3 i = ivec3(floor(p));
    vec3 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    vec4 v = cloudHash(i, period);
    if (volume) v = mix(v, cloudHash(i + ivec3(0, 1, 0), period), f.y);
    vec2 columns = mix(v.xz, v.yw, f.x);
    return mix(columns.x, columns.y, f.z);
}

#include "formation.glsl"
layout(binding=73) uniform sampler2D cloudShadowTex;

// The cache is generated for the current frame's time and dominant light.
float cloudLight(vec3 worldPos,vec3 light,float seconds,float rain) {
    if (!terrestrial) return 1.;
    if (worldPos.y>=CLOUD_BASE+CLOUD_EXTENT || light.y<=.04) return 1.;
    vec3 local = worldPos-positionTime.xyz;
    vec2 uv = (local*cloudPlane(light))/(CLOUD_PITCH*vec2(textureSize(cloudShadowTex,0)));
    float weight = 1.-smoothstep(.425,.50,max(abs(uv.x),abs(uv.y)));
    vec4 t = textureLod(cloudShadowTex,.5+uv,0.);
    float y = max(0.,worldPos.y-CLOUD_BASE);
    vec4 levels = CLOUD_LEVELS;
    vec4 w = clamp((y-levels)/(vec4(levels.yzw,CLOUD_EXTENT)-levels),0.,1.);
    float visibility = mix(t.r,t.g,w.x);
    visibility = mix(visibility,t.b,w.y);
    visibility = mix(visibility,t.a,w.z);
    visibility = mix(visibility,1.,w.w);
    float strength = .87*smoothstep(.04,.085,light.y)*(1.-.53*rain);
    return mix(1.,visibility,strength*weight);
}

// Fit of the liquid water OPAC phase over a uniform disc with the apparent
// solid angle of the square sun (r = 0.0299 rad). Result is per steradian.
// The first component is single scattering. The other two parameterize
// only the directional peaks of Kavora's higher-order solar source.
// Compute once per ray. Changing the disc radius requires a new fit.
vec3 cloudAngularResponse(float cosine, float lightY) {
    float q = 1.0 - cosine;
    float w = 1.0 + cosine;
    vec4 power = vec4(-5.05253, -18.95255, -270.89, -1581.21 - 98377.4 * q) * q;
    float phase = 0.000595455 + dot(vec4(0.28277, 0.422446, 3.33745, 104.231), exp(power));
    vec2 bow = cosine + vec2(0.78997, 0.90311);
    phase += dot(vec4(0.030357, 0.012670, 0.015966, 0.002219),
                 exp(vec4(vec2(-338.204, -3.31662) * w, vec2(-259.67, -1774.04) * bow * bow)));
    vec4 orders = exp(vec4(-925.192, -12.5151, -144.19, -3.80139) * q);
    vec3 response = vec3(phase,
                dot(orders.xy, vec2(26.2883, 0.62779)),
                dot(orders.zw, vec2(0.424445, 0.187763 * (1.0 + 0.34077 * lightY))));
    // The higher-order forward source drops as the sun approaches the horizon.
    response.yz *= 1.0 - 0.31 * (1.0 - smoothstep(0.025, 0.19, lightY)) * smoothstep(0.22, 0.98, cosine);
    return response;
}

// Six growing intervals resolve the optical skin of the local cloud.
// Beyond it, use the same macro volume with a softer reconstruction.
float cloudBeamDepth(vec3 p, float rho, vec3 light, CloudFlow flow, float footprint) {
    float span = min(1680.,(CLOUD_EXTENT-p.y)/max(.001,light.y));
    float sum = 0., a = 0.;
    for (int i=1;i<=6;i++) {
        float b = span*((exp2(float(i)*.875)-1.)/(exp2(5.25)-1.));
        float width = b-a;
        vec3 q = p+light*(a+.44*width);
        float there = cloudDensity(q,flow,max(.78*footprint,width*.53));
        if (i==1) there = mix(there,rho,.20);
        sum += width*there;
        a = b;
    }
    float tau = CLOUD_EXTINCTION*sum;
    if (tau>=14. || light.y<=0.) return tau;
    float extra = 0.;
    for (int i=0;i<5;i++) {
        if (p.y+a*light.y>=CLOUD_EXTENT) break;
        float b = a*1.38;
        vec3 q = p+light*(.5*(a+b));
        vec4 f = cloudEnvelope(q);
        float wet = min(CLOUD_EXTENT*f.a-q.y,440.*flow.rain-260.);
        float d = max(448.*(f.x-.5),wet);
        extra += (b-a)*smoothstep(-170.,177.,d)*(1.-smoothstep(.86,1.,q.y/CLOUD_EXTENT));
        a = b;
    }
    return tau+CLOUD_EXTINCTION*extra*smoothstep(0.,.053,light.y)*(1.-smoothstep(8.,14.,tau));
}

// Conservative delta-scaled two-stream slab. D and U are diffuse
// irradiances divided by pi, with positive optical depth measured down.
// The total net flux J = D - U + B exp(-t/mu) is constant. Integrating
// D' = -k(D-U) + a B exp(-t/mu)/mu from the sky, then imposing the
// Lambertian ground boundary U(T) = A*(D(T)+B exp(-T/mu)), gives J.
vec3 cloudDiffuse(vec2 column, float viewY, float mu, vec3 sky, vec3 beam) {
    const float g = .84;
    const float residual = g/(1.+g);
    const float ordinate = .57735027;
    const float k = .5*(1.-residual)/ordinate;
    const vec3 A = vec3(.198,.179,.134);
    float a = .5*(1.+residual*mu/ordinate);
    vec2 t = (1.-g*g)*vec2(column.x,column.x+column.y);
    vec2 direct = exp(-t/max(.0001,mu));
    vec3 B = (mu/AIR_PI)*beam;
    float gain = a+k*mu;
    vec3 J = (1.-A)*(sky+B*(gain*(1.-direct.y)+direct.y))/(1.+(1.-A)*k*t.y);
    vec3 down = sky-k*J*t.x+B*(gain*(1.-direct.x));
    vec3 up = down-J+B*direct.x;
    // Project the first angular moment onto the camera direction.
    return mix(up,down,.5+.5*residual*viewY/ordinate);
}

// The slab supplies the broad multiple-scattering term. Resolve the
// droplet phase and a diminishing forward lobe along the actual 3D chord.
float cloudDirectional(vec3 response, float tau) {
    vec3 tr = exp(-vec3(1.,.832942,.286279)*tau);
    float source = response.x*tr.x+.39*tau*dot(response.yz,tr.yz);
    return source/(1.+.26*source);
}

// Solve y(t) = y(0)+mu*t+curvature*t^2 for a bounded spherical deck.
// Handle observers in, below or above the layer, including a tangent flight.
vec2 cloudLimits(float y, float mu, float curvature) {
    vec2 delta = vec2(-y,CLOUD_EXTENT-y);
    vec2 q = vec2(mu*mu)+4.*curvature*delta;
    if (q.y<0. || (y>CLOUD_EXTENT && mu>=0.)) return vec2(0.);
    vec2 roots = sqrt(max(vec2(0.),q));
    float t0 = 0., t1 = 0.;
    if (mu>=0.) {
        vec2 t = 2.*delta/max(vec2(1e-7),mu+roots);
        t0 = max(0.,t.x);
        t1 = t.y;
    } else {
        t0 = max(0.,-2.*delta.y/(-mu+roots.y));
        t1 = (-mu+roots.y)/(2.*curvature);
        if (q.x>=0.) {
            // At grazing incidence two intervals may intersect the shell.
            // Keep both and let the density test discard the empty gap.
            float again = (-mu+roots.x)/(2.*curvature);
            if (y<0.) t0 = again;
            else if (again>=CLOUD_RANGE) t1 = min(t1,2.*y/(-mu+roots.x));
        }
    }
    return clamp(vec2(t0,t1),0.,CLOUD_RANGE);
}

vec4 cloudySky(vec3 d, vec3 sun, vec3 camera, float seconds, float rain, out float meanDistance) {
    meanDistance = 0.;
    vec3 air = skyAir(d,sun,rain);
    float curvature = max(1e-9,(1.-d.y*d.y)/(2.*6371000.));
    vec3 origin = cloudOrigin(camera,seconds);
    CloudFlow flow = cloudFlow(seconds,rain);
    vec2 limits = cloudLimits(origin.y,d.y,curvature);
    if (limits.y<=limits.x) return vec4(air,1.);

    vec3 lightDir = sun.y < -0.07 ? -sun : sun;
    float c = clamp(dot(d, lightDir), -1.0, 1.0);
    float lightY = max(lightDir.y, 0.0);
    vec3 response = cloudAngularResponse(c, lightY);
    vec3 baseLight = airLight(7);
    vec3 topLight = airLight(8);
    vec3 upper = airLight(4);
    // Approximate the broad diffuse field at cloud altitude. Desaturate
    // to account for repeated air/cloud exchange without a blue underside.
    upper = mix(upper,vec3(luminance(upper)),.42);
    vec3 radiance = vec3(0.0);
    float tr = 1.0;
    // A bright, partly hidden disc can reveal even tiny residuals.
    float cutoff = mix(.002,.00015,smoothstep(.93,.995,c));
    // Use a single sequence of distances for sky and reflections. Varying its
    // phase with camera height moves distant samples even for a static deck.
    const float ratio = exp2(CLOUD_STEP);
    float shell = firstCloudShell(limits.x);
    float dist = 0.;
    // Bound even a tangent ray travelling through the entire deck.
    const int limit = 2+int(ceil(log2(1.+CLOUD_RANGE/CLOUD_BIAS)/CLOUD_STEP));
    for (int i=0;i<limit;++i) {
        float front = shell-CLOUD_BIAS;
        if (front>=limits.y) break;
        shell *= ratio;
        float nearT = max(front,limits.x);
        float farT = min(shell-CLOUD_BIAS,limits.y);
        float ds = max(0.,farT-nearT);
        float t = .5*(nearT+farT);
        float footprint;
        vec3 p = origin+t*d;
        p.y += t*t*curvature;
        vec2 column;
        float rho = cloudCell(p,d,ds,flow,footprint,column);
        if (rho<.00002) continue;
        float tau = cloudBeamDepth(p,rho,lightDir,flow,footprint);
        vec3 beam = mix(baseLight,topLight,clamp(p.y/CLOUD_EXTENT,0.,1.));
        // A neighbouring tower can intercept sunlight before it reaches
        // this local slab. Exposed sides also admit light at low sun.
        float excess = max(0.,tau-column.x/max(.12,lightY));
        float side = (1.-lightY)*exp(-.50*tau)*smoothstep(0.,1.5,column.x);
        vec3 scatter = cloudDiffuse(column*(.72+.28*rho),d.y,lightY,upper,beam*(.55+.45*exp(-.16*excess)));
        scatter += beam*(cloudDirectional(response,tau)+.121*side);
        float alpha = 1.-exp(-CLOUD_EXTINCTION*ds*rho);
        radiance += tr*alpha*scatter;
        dist += tr*alpha*t;
        tr *= 1.-alpha;
        if (tr<cutoff) break;
    }
    meanDistance = dist/max(1.-tr,.0001);
    float fade = 1.-smoothstep(15200.,23900.,meanDistance);
    float visibility = exp(-meanDistance*(.000041+.000142*rain))*fade;
    float clear = mix(1.,tr,fade);
    if (clear>.9999) meanDistance = 0.;
    // The aerosol aureole between the camera and an opaque cloud also
    // loses its direct beam when the view is close to the light direction.
    float alignment = exp(-26.*(1.-c));
    float power = .84*smoothstep(0.,.07,sun.y)+.26*smoothstep(.07,.18,-sun.y);
    float shade = power*alignment*(1.-tr)*(1.-visibility);
    vec3 color = mix(air,radiance+tr*air,visibility)-air*shade*(1.-clear);
    return vec4(color,clear);
}

vec4 environment(vec3 d) {
    if (inNether) return vec4(0.);
    vec2 res = textureSize(environmentTex,0);
    // Inverse of the horizon-weighted elevation map, with a longitude texel
    // of wraparound at both sides. The solar disc is integrated separately.
    float u = atan(d.z,d.x+1e-7) * .159154943 + .5;
    if (inEnd) {
        float v = asin(clamp(d.y,-1.,1.))*.318309886+.5;
        return textureLod(environmentTex,vec2((1.+u*(res.x-2.))/res.x,v),0.);
    }
    float h = asin(clamp(d.y,0.,1.))*.63661977;
    float v = (sqrt(.16+2.4*h)-.4)/1.2;
    return textureLod(environmentTex,vec2((1.+u*(res.x-2.))/res.x,v),0.);
}

// Convolve a finite square sun with the band of unresolved normal slopes.
// The difference of two CDFs widens the glint without increasing its integral.
vec3 reflectedSky(vec3 dir, float sigma) {
    vec4 env = environment(dir);
    if (!terrestrial) return env.rgb;
    if (dot(dir,solar)<.93) return env.rgb+env.a*skyDiscs(dir,solar,weather);
    vec3 t = vec3(solar.y,-solar.x,0.);
    vec2 u = abs(vec2(dot(dir,t),dir.z));
    // At grazing angles a tilt perpendicular to the plane of incidence
    // has less effect on the reflected direction.
    vec2 w = 2.5*sigma*vec2(1.,max(.53,abs(solar.y)));
    vec2 prob = smoothstep(-w,w,u+.0265)-smoothstep(-w,w,u-.0265);
    vec3 glint = solarDisc(solar,weather)*prob.x*prob.y;
    return env.rgb + glint*env.a;
}
