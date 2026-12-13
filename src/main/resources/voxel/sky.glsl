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

vec3 nightDetails(vec3 d, vec3 sun, float rain) {
    float amount = (1.0 - smoothstep(-0.21, -0.055, sun.y))
                 * (1.0 - rain) * smoothstep(0.0, 0.19, d.y);
    if (amount < 0.002) return vec3(0);
    // Stereographic coordinates avoid a seam across the visible hemisphere.
    vec2 p = d.xz / (1.0 + max(d.y, 0.0));
    vec2 q = p * 153.0;
    vec4 seed = cloudHash(ivec3(floor(q).x, 21, floor(q).y), 512);
    vec2 star = fract(q) - (0.25 + 0.5 * seed.zw);
    float stars = smoothstep(0.948, 1.0, seed.x) * exp(-47.0 * dot(star, star));
    vec3 sky = stars * mix(vec3(0.71, 0.83, 1.0), vec3(1.0, 0.84, 0.62), seed.y);
    float lane = dot(d, normalize(vec3(-0.37, 1.0, 0.63)));
    float dust = cloudNoise(d * 18.0, 128, true);
    dust += cloudNoise(d * 57.0, 256, true) * 0.45;
    sky += vec3(0.068, 0.052, 0.047) * exp(-48.0 * lane * lane) * dust * dust;
    if (dot(d, sun) < -0.9995) {
        sky -= moonTint() * vec3(0.68, 0.65, 0.60) * cloudNoise(d * 118.0, 512, true)
             * (1.0 - rain);
    }
    return sky * amount;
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
    float visibility = mix(t.r,t.g,min(1.,y/128.));
    visibility = mix(visibility,t.b,clamp((y-128.)/128.,0.,1.));
    visibility = mix(visibility,t.a,clamp((y-256.)/256.,0.,1.));
    visibility = mix(visibility,1.,clamp((y-512.)/512.,0.,1.));
    float strength = .87*smoothstep(.04,.085,light.y)*(1.-.53*rain);
    return mix(1.,visibility,strength*weight);
}

// Fit of the liquid water OPAC phase over a uniform disc with the apparent
// solid angle of the square sun (r = 0.0299 rad). Result is per steradian.
// The first component is single scattering. The other three parameterize
// a positive fit of Kavora's disc-averaged, higher order solar source.
// Compute once per ray. Changing the disc radius requires a new fit.
vec4 cloudAngularResponse(float cosine, float lightY) {
    float q = 1.0 - cosine;
    float w = 1.0 + cosine;
    vec4 power = vec4(-5.05253, -18.95255, -270.89, -1581.21 - 98377.4 * q) * q;
    float phase = 0.000595455 + dot(vec4(0.28277, 0.422446, 3.33745, 104.231), exp(power));
    vec2 bow = cosine + vec2(0.78997, 0.90311);
    phase += dot(vec4(0.030357, 0.012670, 0.015966, 0.002219),
                 exp(vec4(vec2(-338.204, -3.31662) * w, vec2(-259.67, -1774.04) * bow * bow)));
    vec4 orders = exp(vec4(-925.192, -12.5151, -144.19, -3.80139) * q);
    vec4 response = vec4(phase,
                dot(orders.xy, vec2(26.2883, 0.62779)),
                0.007293 + dot(orders.zw, vec2(0.424445, 0.187763 * (1.0 + 0.34077 * lightY))),
                0.009001 + 0.065041 * lightY);
    // The higher-order forward source drops as the sun approaches the horizon.
    response.yzw *= 1.0 - 0.31 * (1.0 - smoothstep(0.025, 0.19, lightY)) * smoothstep(0.22, 0.98, cosine);
    return response;
}

// Nested near-field samples retain the fine relief of an exposed sunward
// face. Broad taps farther away estimate shadowing by neighbouring towers.
float cloudBeamDepth(vec3 p, float rho, vec3 light, CloudFlow flow, float footprint, out float relief) {
    float span = min(1640.,(CLOUD_EXTENT-p.y)/max(.001,light.y));
    float sum = 0., a = 0.;
    relief = 0.;
    const int steps = 5;
    for (int i=1;i<=steps;++i) {
        float u = float(i)/float(steps);
        float b = u*u*span;
        float width = b-a;
        vec3 q = p+light*(a+.435*width);
        float sampleWidth = max(.53*footprint,width*.62);
        float there = cloudDensity(q,flow,sampleWidth);
        if (i==1) {
            relief = smoothstep(-.28,.37,rho-there);
            there = mix(there,rho,.16);
        }
        sum += width*there;
        a = b;
    }
    return CLOUD_EXTINCTION*sum;
}

// Low-sun shadow of distant cumulus. Approximate the integrated
// weather profile over each long interval with a soft rectangular column.
// The normalized CDF is linear in the interior and C1 at both edges.
vec2 cloudProfileCDF(vec2 x) {
    vec2 a = max(.12-abs(x),vec2(0.));
    vec2 b = max(.12-abs(x-1.),vec2(0.));
    return clamp(x,0.,1.)+(a*a-b*b)/.48;
}

float cloudFarDepth(vec3 p, vec3 light, float rain, float nearDepth) {
    if (nearDepth>=15. || light.y<=0. || p.y+1640.*light.y>=CLOUD_EXTENT) return nearDepth;
    const vec4 ends = vec4(2500.,3800.,5600.,8100.);
    float a = 1640., extra = 0.;
    for (int i=0;i<4;++i) {
        if (p.y+a*light.y>=CLOUD_EXTENT) break;
        float b = ends[i];
        vec3 q = p+light*(.5*(a+b));
        vec2 f = textureLod(cloudWeatherTex,(q.xz-q.y*vec2(.27,.095))/32768.,0.).xy;
        float water = f.x+.39*rain;
        float group = smoothstep(.46,.684,water);
        float tower = clamp(.81*f.y+.41*f.x-.1,0.,1.);
        float extent = CLOUD_EXTENT*(.225+.775*tower*tower)*(.44+.56*group);
        float m = clamp(water,.46,.83)-.46;
        float h = .421+.946*m;
        float avg = group*(.0393+m*(.608+2.314*m)+.086*group);
        float centre = (q.y/extent+.0223-.289*m)/h;
        float width = max(.075,.5*(b-a)*light.y/(extent*h));
        vec2 band = cloudProfileCDF(centre+vec2(-width,width));
        extra += (b-a)*avg*((band.y-band.x)/(2.*width*h));
        a = b;
    }
    // The disc is partially below the horizon near sunset. Suppress the
    // long-range point-light estimate over one apparent solar diameter.
    return nearDepth+CLOUD_EXTINCTION*extra*smoothstep(0.,.053,light.y)
                     *(1.-smoothstep(9.,15.,nearDepth));
}

float cloudBeamSource(vec4 response, float tau, float rho) {
    vec4 atten = exp(vec4(-1.0, -0.832942, -0.286279, -0.238789) * tau
                     - vec4(0.0, 0.0, 0.0, 0.719213 * rho));
    return response.x * atten.x + tau * dot(response.yz, atten.yz) + response.w * (1.0 - atten.w);
}

// Compact fit of a conservative plane-parallel transport solve. The two
// directional terms describe escape near the boundaries. All remaining
// probability is split between the sky and ground by a diffusion estimate.
// View-dependent factors are constant on the camera ray.
vec3 cloudEscapeFactors(float mu) {
    float bias = mu*(.7147*inversesqrt(mu*mu+.012456)+.20941);
    return vec3(.5+.5*bias, 1./(.23715+2.36404*abs(mu)+.001*mu*mu), 7.1256*mu);
}

float cloudSkyFraction(vec2 column, vec3 factors) {
    vec2 escape = vec2(factors.x,1.-factors.x)*exp(-column*factors.y);
    float core = .5+(.61884*(column.y-column.x)+factors.z)/(16.827+column.x+column.y);
    return escape.x+(1.-escape.x-escape.y)*clamp(core,0.,1.);
}

// Diffuse two-stream return from a Lambertian ground, summed over repeated
// sky-ground exchanges. Delta scaling keeps the forward peak in the beam.
vec3 cloudGroundReturn(vec3 sky, vec3 beam, float lightY, float total) {
    const vec3 albedo = vec3(.198,.179,.134);
    float depth = .14771*total;
    float forward = exp(-1.85229*depth/max(lightY,.001));
    float flux = lightY*(.57735+lightY+(.57735-lightY)*forward)/AIR_PI;
    return albedo*(1.1547*sky+flux*beam)/(1.1547+depth*(1.-albedo));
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

vec4 cloudySky(vec3 d, vec3 sun, vec3 camera, float seconds, float rain, bool reflection, out float meanDistance) {
    meanDistance = 0.;
    vec3 air = skyAir(d,sun,rain);
    vec3 background = air;
    if (!reflection) background += nightDetails(d,sun,rain);
    float curvature = max(1e-9,(1.-d.y*d.y)/(2.*6371000.));
    vec3 origin = cloudOrigin(camera,seconds);
    CloudFlow flow = cloudFlow(seconds,rain);
    vec2 limits = cloudLimits(origin.y,d.y,curvature);
    if (limits.y<=limits.x) return vec4(background,1.);

    vec3 lightDir = sun.y < -0.07 ? -sun : sun;
    float c = clamp(dot(d, lightDir), -1.0, 1.0);
    float lightY = max(lightDir.y, 0.0);
    vec4 response = cloudAngularResponse(c, lightY);
    vec3 baseLight = airLight(7);
    vec3 topLight = airLight(8);
    vec3 factors = cloudEscapeFactors(d.y);
    vec3 upper = airLight(4);
    // Approximate the broad diffuse field at cloud altitude. Desaturate
    // to account for repeated air/cloud exchange without a blue underside.
    upper = mix(upper,vec3(luminance(upper)),.61);
    vec3 radiance = vec3(0.0);
    float tr = 1.0;
    // A bright, partly hidden disc can reveal even tiny residuals.
    float cutoff = mix(.002,.00015,smoothstep(.93,.995,c));
    // Use a single sequence of distances for sky and reflections. Varying its
    // phase with camera height moves distant samples even for a static deck.
    const float ratio = exp2(CLOUD_STEP);
    float shell = firstCloudShell(limits.x);
    float dist = 0.;
    // Normal ground rays visit about 34 to 46 shells. Keep a higher ceiling
    // for the rare case of looking along the entire deck during flight.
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
        float relief;
        float tau = cloudBeamDepth(p,rho,lightDir,flow,footprint,relief);
        tau = cloudFarDepth(p,lightDir,rain,tau);
        float source = cloudBeamSource(response,tau,rho);
        float broad = (.040+.101*relief+.008*c)*exp(-.69*tau);
        vec3 beam = mix(baseLight,topLight,clamp(p.y/CLOUD_EXTENT,0.,1.));
        vec3 lower = cloudGroundReturn(upper,beam,lightY,column.x+column.y);
        float skyWeight = cloudSkyFraction(column,factors);
        vec3 scatter = mix(lower,upper,skyWeight)+beam*(broad+source/(1.+.203*source));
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
    return vec4(color+(background-air)*clear,clear);
}

vec4 cloudySky(vec3 d, vec3 sun, vec3 camera, float seconds, float rain, bool reflection) {
    float distanceMeters;
    return cloudySky(d,sun,camera,seconds,rain,reflection,distanceMeters);
}

// Distance is the first moment of the opacity contribution, zero on a clear ray.
vec4 cloudView(vec3 d, vec3 sun, vec3 camera, float seconds, float rain, out float meanDistance) {
    vec4 sky = cloudySky(d,sun,camera,seconds,rain,false,meanDistance);
    sky.rgb += skyDiscs(d,sun,rain)*sky.a;
    return sky;
}

vec3 renderSky(vec3 dir, vec3 sunDir, vec3 cameraWorld, float timeSeconds, float rain) {
    float distanceMeters;
    return cloudView(dir,sunDir,cameraWorld,timeSeconds,rain,distanceMeters).rgb;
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
