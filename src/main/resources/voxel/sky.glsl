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
    return mix(sky, storm * (1.52 - y * 0.52), rain * 0.88);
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
    float body = cloudNoise(vec3(plane.x / 1024.0, 52.0 + h * 1.3, plane.y / 1024.0), 64, true);
    float shape = pattern * 0.40 + body * 0.60 + rain * 0.27;
    float profile = 0.20 * h + 0.25 * h * h + 0.19 * (1.0 - smoothstep(0.0, 0.15, h));
    float density = shape - profile - 0.507;
    if (density <= -0.18) return 0.0;
    if (footprint < 168.0) {
        vec3 billow = vec3(p.x, p.y * 1.28, p.z) / 64.0;
        density += (0.22 - 0.22 * smoothstep(47.0, 168.0, footprint)) * (cloudNoise(billow, 1024, true) - 0.5);
    }
    if (footprint < 64.0) {
        float fine = cloudNoise(vec3(plane.x, p.y * 5.0, plane.y) / 128.0, 512, true);
        density += 0.109 * (1.0 - smoothstep(17.0, 64.0, footprint)) * (fine - 0.5);
    }
    if (footprint < 32.0) {
        float whorl = cloudNoise(p / 16.0, 4096, true);
        density += 0.043 * (1.0 - smoothstep(13.0, 32.0, footprint)) * (whorl - 0.5);
    }
    return smoothstep(0.0, 0.20, density) * smoothstep(0.0, 0.07, h);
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

vec3 cloudySky(vec3 d, vec3 sun, vec3 camera, float seconds, float rain, bool reflection) {
    vec3 air = skyAir(d, sun, rain);
    vec3 background = air + skyDiscs(d, sun, rain);
    if (!reflection) background += nightDetails(d, sun, rain);
    // A shallow spherical cap bends the layer away at the horizon. Solve
    // t * d.y + t^2 / (2 R) = height using the stable quadratic root.
    const float radius = 205000.0;
    float base = 476.0 - camera.y;
    vec2 delta = vec2(base, base + 220.0);
    vec2 discriminant = vec2(d.y * d.y) + (2.0 / radius) * delta;
    if (discriminant.y < 0.0 || (d.y <= 0.0 && base > 0.0)) return background;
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
    if (span <= 0.0) return background;
    vec3 origin = vec3(camera.x - 5.0 * seconds, -base, camera.z - seconds);

    float day = smoothstep(-0.15, 0.12, sun.y);
    vec3 lightDir = sun.y < -0.07 ? -sun : sun;
    float c = clamp(dot(d, lightDir), -1.0, 1.0);
    float phase = 0.37 + 0.33 * c * c + 0.093 / (1.021 - c);
    float gold = 1.0 - smoothstep(0.0, 0.36, abs(sun.y));
    vec3 beam = mix(vec3(1.92, 1.80, 1.63), vec3(2.66, 1.08, 0.15), gold)
              * smoothstep(-0.068, 0.076, sun.y);
    beam += vec3(0.042, 0.051, 0.069) * smoothstep(0.09, 0.24, -sun.y);
    beam *= 1.0 - 0.93 * rain;
    vec3 ambient = mix(vec3(0.013, 0.020, 0.035),
                       mix(vec3(0.41, 0.47, 0.57), vec3(0.58, 0.27, 0.095), gold), day);
    ambient *= 1.0 - 0.43 * rain;
    vec3 radiance = vec3(0.0);
    float tr = 1.0;
    // All directions sample the same shells around the camera. Re-partitioning
    // the full cloud interval per ray causes visible bands near the horizon.
    float increment = reflection ? 0.067 : 0.015;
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
        float footprint = increment * (380.0 + front);
        vec3 p = origin + t * d;
        p.y += t * t * (0.5 / radius);
        float rho = cloudDensity(p, rain, footprint);
        if (rho < 0.0002) continue;
        float shadow = cloudDensity(p + lightDir * 38.0, rain, max(footprint, 68.0));
        if (!reflection) shadow += 1.65 * cloudDensity(p + lightDir * 112.0, rain, 172.0);
        else shadow *= 2.2;
        // Single scattering and a broad, less attenuated higher-order lobe.
        float tau = 1.38 * shadow + 0.45 * rho;
        float source = phase * exp(-tau) + 0.34 * exp(-0.31 * tau);
        vec3 scatter = ambient * (0.70 + 0.68 * p.y / 220.0) + beam * source;
        float alpha = 1.0 - exp(-0.036 * ds * rho);
        radiance += tr * alpha * scatter;
        tr *= 1.0 - alpha;
        if (tr < 0.008) break;
    }
    float visibility = exp(-limits.x * (0.000167 + 0.00019 * rain))
                     * (1.0 - smoothstep(5000.0, 10900.0, limits.x));
    return mix(air, radiance + tr * air, visibility)
         + (background - air) * mix(1.0, tr, smoothstep(0.005, 0.07, d.y));
}

vec3 renderSky(vec3 dir, vec3 sunDir, vec3 cameraWorld, float timeSeconds, float rain) {
    return cloudySky(dir, sunDir, cameraWorld, timeSeconds, rain, false);
}

vec3 reflectedSky(vec3 dir, vec3 sunDir, vec3 cameraWorld, float timeSeconds, float rain) {
    return cloudySky(dir, sunDir, cameraWorld, timeSeconds, rain, true);
}
