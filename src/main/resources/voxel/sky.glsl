// All outputs are scene linear. Sun and view vectors point away from the observer.
// Use the same optical path approximation for direct light and the solar disc.
vec3 solarTransmission(float elevation) {
    float airMass = inversesqrt(elevation * elevation + 0.0025);
    return exp(-vec3(0.049, 0.112, 0.248) * (airMass - 1.0));
}

vec3 sunColor(vec3 sunDir, float rain) {
    float y = max(sunDir.y, 0.0);
    float visible = smoothstep(-0.025, 0.025, sunDir.y);
    return vec3(1.40, 1.33, 1.22) * solarTransmission(y) * visible * (1.0 - 0.93 * rain);
}

// Optical length saturates at the horizon. Twilight is driven by the sun
// still illuminating the upper atmosphere after disappearing at sea level.
vec3 skyAir(vec3 d, vec3 sun, float rain) {
    float y = max(0.0, d.y);
    float c = clamp(dot(d, sun), -1.0, 1.0);
    float day = smoothstep(-0.16, 0.12, sun.y);
    float dusk = 1.0 - smoothstep(0.03, 0.50, abs(sun.y));
    float glow = max(c, 0.0);
    glow *= glow;
    float slant = inversesqrt(y * y + 0.012);
    vec3 rayleigh = 1.0 - exp(-vec3(0.081, 0.189, 0.42) * slant);
    vec3 blue = rayleigh * (1.25 + 0.54 * c * c) * vec3(0.76, 0.99, 1.13);
    float haze = exp(-y * 7.0);
    vec3 daySky = mix(blue, vec3(0.83, 0.95, 1.02), haze * 0.79);
    vec3 warm = mix(vec3(0.51, 0.31, 0.17), vec3(1.74, 0.51, 0.078), glow * glow);
    float band = exp(-y * (6.6 - 2.8 * glow));
    vec3 twilight = mix(blue * vec3(0.49, 0.57, 0.48), warm, band);
    vec3 sky = mix(daySky, twilight, dusk);

    vec3 night = mix(vec3(0.005, 0.011, 0.028), vec3(0.058, 0.079, 0.108), haze);
    float sunset = smoothstep(-0.18, 0.0, sun.y);
    sky = mix(night, sky, day);
    sky += vec3(0.42, 0.19, 0.026) * sunset * dusk * band * glow;
    // Finite-width aerosol aureoles around the sun and moon. Keep these
    // separate from their sharply bounded discs for cloud occlusion.
    float halo = 0.015 / (0.012 + (1.0 - c)) + 0.00095 / (0.00052 + (1.0 - c));
    sky += halo * sunset * mix(vec3(1.55, 1.43, 1.20), vec3(2.65, 1.02, 0.14), dusk);
    sky += (1.0 - day) * vec3(0.091, 0.105, 0.143) * 0.014 / (1.014 + c);
    vec3 storm = mix(vec3(0.014, 0.019, 0.028), vec3(0.36, 0.397, 0.451), day);
    return mix(sky, storm * (1.52 - y * 0.52), rain * 0.88) * mix(0.88, 0.31, day);
}

vec3 skyDiscs(vec3 d, vec3 sun, float rain) {
    float c = dot(d, sun);
    // Align the square solar disc to the east-west arc, including at zenith.
    vec3 tangent = normalize(cross(sun, abs(sun.z) < 0.98 ? vec3(0, 0, 1) : vec3(1, 0, 0)));
    vec2 uv = vec2(dot(tangent, d), dot(cross(sun, tangent), d));
    float radius = max(abs(uv.x), abs(uv.y));
    float discMask = 1.0 - smoothstep(0.025, 0.028, radius);
    float lunar = 1.0 - smoothstep(0.0010, 0.0012, dot(uv, uv));
    vec3 disc = c > 0.0 ? 10.0 * sunColor(sun, rain) * discMask : vec3(0.99, 0.94, 0.82) * lunar;
    return disc * smoothstep(-0.015, 0.025, d.y) * (1.0 - rain);
}

vec3 fastSky(vec3 dir, vec3 sunDir, float rain) {
    return skyAir(dir, sunDir, rain) + skyDiscs(dir, sunDir, rain);
}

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
        sky -= vec3(0.68, 0.65, 0.60) * cloudNoise(d * 118.0, 512, true)
             * (1.0 - rain);
    }
    return sky * amount;
}

// p.y is height in metres above the condensation base. Horizontal weather
// sets coverage and vertical development. Smaller 3D scales erode the edge.
float cloudDensity(vec3 p, float rain, float footprint) {
    float h = p.y * (1.0 / 220.0);
    if (h <= 0.0 || h >= 1.0) return 0.0;
    float pattern = cloudNoise(vec3(p.x / 1024.0, 31.0, p.z / 1024.0), 64, false);
    mat2 twist = mat2(3, 2, -2, 3);
    vec2 plane = twist * (p.xz + p.y * vec2(0.22, 0.11));
    float body = cloudNoise(vec3(plane.x / 1024.0, 52.0 + h * 1.06, plane.y / 1024.0), 64, true);
    float shape = pattern * 0.43 + body * 0.57 + rain * 0.27;
    float profile = 0.43 * h * h + 0.26 * (1.0 - smoothstep(0.0, 0.19, h));
    float density = shape - profile - 0.564;
    if (density <= -0.25) return 0.0;
    if (footprint < 168.0) {
        vec3 billow = vec3(p.x, p.y * 1.52, p.z) * (1.0 / 64.0) + vec3(0.48, 0.0, -0.56) * body;
        density += (0.24 - 0.24 * smoothstep(47.0, 168.0, footprint)) * (cloudNoise(billow, 1024, true) - 0.5);
    }
    if (footprint < 64.0) {
        float fine = cloudNoise(vec3(plane.x, p.y * 5.0, plane.y) / 128.0, 512, true);
        density += 0.146 * (1.0 - smoothstep(17.0, 64.0, footprint)) * (fine - 0.5);
    }
    if (footprint < 32.0) {
        float whorl = cloudNoise(vec3(p.x + 0.2 * p.y, p.y * 0.61, p.z - 0.15 * p.y) / 8.0, 8192, true);
        density += 0.061 * (1.0 - smoothstep(10.0, 32.0, footprint)) * (whorl - 0.5);
    }
    return smoothstep(0.0, 0.166, density) * smoothstep(0.0, 0.07, h);
}

// Sample the same advected density as the visible deck at two broad footprints.
float cloudLight(vec3 worldPos,vec3 sunDir,float time,float rain) {
    vec3 origin = worldPos - vec3(5.*time,476.,time);
    float nearT = (44.-origin.y)/max(sunDir.y,.04);
    float farT = (112.-origin.y)/max(sunDir.y,.04);
    if (farT<0.) return 1.;
    float a = cloudDensity(origin+sunDir*max(nearT,0.),rain,124.);
    float b = cloudDensity(origin+sunDir*farT,rain,164.);
    return 1.-.55*smoothstep(.045,.21,sunDir.y)*smoothstep(0.,1.4,a+b);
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

// Optical depths on a bounded ray towards the solar or lunar source.
// Sample widths sum to the segment length, exact for a uniform medium.
float cloudBeamDepth(vec3 p, float rho, vec3 lightDir, float rain, float footprint, bool reflection) {
    float span = min(440.0, (220.0 - p.y) / max(0.001, lightDir.y));
    vec3 ray = span * lightDir;
    float a = cloudDensity(p + ray * 0.117, rain, max(footprint, 68.0));
    float b = cloudDensity(p + ray * (reflection ? 0.60 : 0.45), rain, 172.0);
    float density = 0.053 * rho;
    if (reflection) density += 0.274 * a + 0.673 * b;
    else density += 0.192 * a + 0.400 * b + 0.355 * cloudDensity(p + ray * 0.84, rain, 200.0);
    return 0.036 * span * density;
}

float cloudBeamSource(vec4 response, float tau, float rho) {
    vec4 atten = exp(vec4(-1.0, -0.832942, -0.286279, -0.238789) * tau
                     - vec4(0.0, 0.0, 0.0, 0.719213 * rho));
    return response.x * atten.x + tau * dot(response.yz, atten.yz) + response.w * (1.0 - atten.w);
}

vec4 cloudySky(vec3 d, vec3 sun, vec3 camera, float seconds, float rain, bool reflection) {
    vec3 air = skyAir(d, sun, rain);
    vec3 background = air;
    if (!reflection) background += nightDetails(d, sun, rain);
    // A shallow spherical cap bends the layer away at the horizon. Solve
    // t * d.y + t^2 / (2 R) = height using the stable quadratic root.
    const float radius = 205000.0;
    float base = 476.0 - camera.y;
    vec2 delta = vec2(base, base + 220.0);
    vec2 discriminant = vec2(d.y * d.y) + (2.0 / radius) * delta;
    if (discriminant.y < 0.0 || (d.y <= 0.0 && base > 0.0)) return vec4(background,1.);
    vec2 root = sqrt(max(discriminant, vec2(0.0)));
    vec2 limits;
    if (d.y < 0.0) {
        // The camera may be within or above the layer when flying.
        limits = -2.0 * delta.yx / (-d.y + root.yx);
        if (discriminant.x < 0.0) limits.y = radius * (root.y - d.y);
    } else {
        limits = 2.0 * delta / max(vec2(0.00001), d.y + root);
    }
    limits = clamp(limits, 0.0, 12800.0);
    float span = limits.y - limits.x;
    if (span <= 0.0) return vec4(background,1.);
    vec3 origin = vec3(camera.x - 5.0 * seconds, -base, camera.z - seconds);

    float day = smoothstep(-0.15, 0.12, sun.y);
    vec3 lightDir = sun.y < -0.07 ? -sun : sun;
    float c = clamp(dot(d, lightDir), -1.0, 1.0);
    float lightY = max(lightDir.y, 0.0);
    vec4 response = cloudAngularResponse(c, lightY);
    float gold = 1.0 - smoothstep(0.0, 0.36, abs(sun.y));
    vec3 beam = mix(vec3(6.4, 6.08, 5.57), vec3(5.55, 2.38, 0.46), gold)
              * smoothstep(-0.068, 0.076, sun.y);
    beam += vec3(0.078, 0.093, 0.124) * smoothstep(0.09, 0.24, -sun.y);
    beam *= 1.0 - 0.93 * rain;

    // Diffuse transport uses complementary sky and terrain weights.
    vec3 upper = mix(vec3(0.016, 0.026, 0.046),
                     mix(vec3(0.45, 0.53, 0.63), vec3(0.58, 0.28, 0.10), gold), day);
    upper *= 1.0 - 0.43 * rain;
    vec3 lower = (upper + beam * (0.17 * lightY)) * vec3(0.198, 0.179, 0.134);
    vec3 radiance = vec3(0.0);
    float tr = 1.0;
    // All directions sample the same shells around the camera. Re-partitioning
    // the full cloud interval per ray causes visible bands near the horizon.
    float increment = reflection ? 0.053 : 0.015;
    float logStep = log2(1.0 + increment);
    float shell = exp2(floor(log2(limits.x + 380.0) / logStep) * logStep);
    for (int i = 0; i < 53; ++i) {
        float front = shell - 380.0;
        if (front >= limits.y) break;
        shell *= 1.0 + increment;
        float nearT = max(front, limits.x);
        float farT = min(shell - 380.0, limits.y);
        float ds = farT - nearT;
        float t = (nearT + farT) * 0.5;
        float footprint = (reflection ? 0.026 : increment) * (380.0 + front);
        vec3 p = origin + t * d;
        p.y += t * t * (0.5 / radius);
        float rho = cloudDensity(p, rain, footprint);
        if (rho < 0.0002) continue;
        float tau = cloudBeamDepth(p, rho, lightDir, rain, footprint, reflection);
        float source = cloudBeamSource(response, tau, rho);
        // Broader directional diffuse contribution to the upper boundary.
        float cap = exp(-0.54 * tau);
        float broad = (0.077 + 0.045 * c) * cap;
        float skyWeight = clamp(0.551 + 0.269 * d.y + 0.900 * p.y / 220.0 - 0.225 * rho - 0.115 * rain, 0.0, 1.0);
        // Limit peaks to match the stylized solar disc before bloom and TAA.
        vec3 scatter = mix(lower, upper, skyWeight) + beam * (broad + source / (1.0 + 0.235 * source));
        float alpha = 1.0 - exp(-0.036 * ds * rho);
        radiance += tr * alpha * scatter;
        tr *= 1.0 - alpha;
        if (tr < 0.008) break;
    }
    float visibility = exp(-limits.x * (0.000229 + 0.00019 * rain))
                     * (1.0 - smoothstep(5000.0, 10900.0, limits.x));
    float clear = mix(1.0, tr, smoothstep(0.005, 0.07, d.y));
    return vec4(mix(air, radiance + tr * air, visibility) + (background-air)*clear, clear);
}

vec3 renderSky(vec3 dir, vec3 sunDir, vec3 cameraWorld, float timeSeconds, float rain) {
    vec4 sky = cloudySky(dir, sunDir, cameraWorld, timeSeconds, rain, false);
    return sky.rgb + skyDiscs(dir, sunDir, rain)*sky.a;
}

vec4 environment(vec3 d) {
    vec2 res = textureSize(environmentTex,0);
    // Inverse of the horizon-weighted elevation map, with a longitude texel
    // of wraparound at both sides. The solar disc is integrated separately.
    float u = atan(d.z,d.x+1e-7) * .159154943 + .5;
    float h = asin(clamp(d.y,0.,1.))*.63661977;
    float v = (sqrt(.16+2.4*h)-.4)/1.2;
    return textureLod(environmentTex,vec2((1.+u*(res.x-2.))/res.x,v),0.);
}

// Convolve a finite square sun with the band of unresolved normal slopes.
// The difference of two CDFs widens the glint without increasing its integral.
vec3 reflectedSky(vec3 dir, float sigma) {
    vec4 env = environment(dir);
    if (dot(dir,solar)<.93) return env.rgb+env.a*skyDiscs(dir,solar,weather);
    vec3 t = vec3(solar.y,-solar.x,0.);
    vec2 u = abs(vec2(dot(dir,t),dir.z));
    vec2 w = vec2(2.2*sigma);
    vec2 prob = smoothstep(-w,w,u+.0265)-smoothstep(-w,w,u-.0265);
    vec3 glint = 19.*sunColor(solar,weather)*(1.-weather)*prob.x*prob.y;
    return env.rgb + glint*env.a;
}
