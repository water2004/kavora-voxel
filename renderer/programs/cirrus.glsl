#ifndef KAVORA_HIGH_ICE_GLSL
#define KAVORA_HIGH_ICE_GLSL

// Physical world Y in blocks. The atmosphere interface expects km above sea.
const float ICE_ELEVATION = 5504.;
const float ICE_DEPTH = 240.;
const float ICE_TILT = .0045;

#ifdef BAKE_CIRRUS
// Interpolate the local horizon shift across the visible sky at twilight.
// Bake both sources separately so neither is gated by a camera-side sunset.
void iceBeams(uint i, float sy, float rain) {
    if (i < 9u || i > 12u) return;
    bool moon = i >= 11u;
    float mu = (moon ? -sy : sy) + (((i & 1u) != 0u) ? -ICE_TILT : ICE_TILT);
    vec3 flux = moon ? FLUX_M * smoothstep(.074, .14, -sy) : FLUX_S;
    vec3 beam = beamAt((ICE_ELEVATION - 63.) * .001, mu, rain);
    imageStore(skyViewOut, ivec2(int(i), 0), vec4(flux * beam, 1.));
}
#else

layout(binding=90) uniform sampler2DArray iceFields;

vec2 iceAxes(vec2 v) {
    return vec2(dot(v, vec2(.8, .6)), dot(v, vec2(-.6, .8)));
}

// Unit-integral angular kernel. A narrow forward lobe represents the sunward
// glint on ice crystals. The broad lobe keeps the side and back scatter lit.
float iceAngular(float mu, float asym) {
    float r = inversesqrt(1. + asym * (asym - 2. * mu));
    return (1. - asym * asym) * (.07957747155 * r) * r * r;
}

// Schneider, Nubis Evolved (2022), slide 65. Each point on the type axis
// mixes exactly two neighbouring families, with a cubic coverage response.
float iceColumn(float shape, vec2 response) {
    return response.y * pow(clamp(shape, 0., 1.), response.x);
}

// Four midpoint evaluations along the light. On this short path the synoptic
// state is held constant. Only the RGB morphology texture moves under the ray.
float iceShadow(vec2 uv, float lod, vec3 weights, vec2 response, float column,
                float height, vec3 L) {
    float rise = 1. - height;
    float secant = 1. / max(.092, L.y);
    float mass = rise * rise * (1. + 2. * height) * secant;
    vec2 offset = iceAxes(L.xz) * (rise * secant * ICE_DEPTH);
    float footprint2 = dot(offset, offset) * exp2(-2. * lod) / 256.;
    if (footprint2 < .25) return mass * column;

    float sum = 0.;
    float total = 0.;
    float mip = max(lod, .5 * log2(max(1., dot(offset, offset) / (192.*192.))));
    for (int i = 0; i < 4; ++i) {
        float f = (float(i) + .5) * .25;
        float h = height + f * rise;
        float w = h * (1. - h);
        vec3 tex = textureLod(iceFields, vec3(uv + offset * (f / 16384.), 0.), mip).rgb;
        sum += w * iceColumn(dot(weights, tex), response);
        total += w;
    }
    return mass * mix(column, sum / max(total, 1.e-5), smoothstep(.25, 2.25, footprint2));
}

// Analytic integration of 6*h*(1-h), with h normalized to the slab.
// The first moment supplies a stable texture location even for clipped rays.
vec4 iceInterval(vec3 d, float startHeight, vec2 span, vec2 salt, out float at) {
    float ds = span.y - span.x;
    float mid = clamp(startHeight + d.y * (.5 * (span.x + span.y) / ICE_DEPTH), 0., 1.);
    float dh = d.y * (ds / ICE_DEPTH);
    float mass = max(0., 6. * mid * (1. - mid) - .5 * dh * dh);
    float bias = .5 * dh * (1. - 2. * mid) / max(mass, 1.e-6);
    at = span.x + ds * (.5 + bias);
    if (mass * ds < .001) return vec4(0.);
    float h = clamp(mid + bias * dh, 0., 1.);
    vec2 travel = iceAxes(d.xz) * at;

    // Include the projected pixel and the unresolved along-ray extent.
    float pixel = 1.4 * at / (max(float(screen.y), 1.) * viewMagnification());
    float area = max(pixel * inversesqrt(max(.085, abs(d.y))), .032 * ds * length(d.xz));
    float lod = log2(max(1., area / 16.));
    // Skew only the large-scale coordinate. Without this offset, both fields
    // repeat together after six morphology tiles. Keep world-origin arithmetic
    // integral through the reduction, even at negative border coordinates.
    const uvec2 skew = uvec2(53u, 71u);
    uvec2 cell = (uvec2(viewOrigin.xz) * skew) & uvec2(0x03ffffffu);
    vec2 offset = (vec2(cell) + vec2(skew) * (eye.xz + d.xz * at)) / 67108864.;
    vec2 climate = icePhaseUV.zw + travel / 98304.;
    vec4 front = textureLod(iceFields, vec3(climate + salt + offset, 1.), max(0., lod - 2.58496));
    // Integer rotations keep both longitude wraps continuous. Regional
    // moisture, the synoptic field and the falling crystals move separately.
    vec2 regionUV = mat2(6., -8., 8., 6.) * climate + salt.yx + offset;
    vec4 region = textureLod(iceFields, vec3(regionUV, 1.), lod + .74);
    vec2 uv = icePhaseUV.xy + travel / 16384. + salt.yx
            + .52 * (front.ba - .5) + .056 * (region.ba - .5);
    vec4 pattern = textureLod(iceFields, vec3(uv, 0.), lod);

    // Add substructure only within the parent trails. Use a difference
    // of mip levels so the contribution vanishes as it goes out of focus.
    float fineLod = log2(max(1., area / 4.8));
    vec3 fineUV = vec3(mat2(3., 1., -1., 3.) * uv + salt, 0.);
    vec4 fibers = textureLod(iceFields, fineUV, fineLod);
    vec4 mean = textureLod(iceFields, fineUV, max(fineLod, 3.45));
    float contrast = dot(fibers - mean, vec4(.92, .53, .36, .04));
    pattern.rgb *= clamp(1. + 1.74 * contrast, .06, 1.75);

    float wet = clamp(.74 * weather + .26 * thunderLevel, 0., 1.);
    float kind = .34 + 1.26 * (front.g - .31) + .53 * (region.g - .31);
    float u = mix(clamp(kind, 0., 1.), .5, .42 * wet);
    float local = .46 * (pattern.a - .519) + .30 * (region.r - .651);
    float cover = clamp(.642 + local + .80 * (front.r - .651)
                        + .136 * wet + .21 * (skyScale.x - 1.), 0., .94);

    vec3 weights = max(vec3(1. - 2. * u, 1. - abs(2. * u - 1.), 2. * u - 1.), vec3(0.));
    vec2 response = vec2(1.9 - 1.8 * cover, .84 * min(1., 2. * cover * cover * cover));
    float column = iceColumn(dot(weights, pattern.rgb), response);
    float tau = column * (mass * ds / ICE_DEPTH);
    if (tau < .0001) return vec4(0.);

    // At Y=5504 the geometric horizon is at mu=-.0413. Include the full
    // .0265 rad solar disc and the far-end curvature before switching beams.
    bool lunar = solar.y < -.074;
    vec3 L = lunar ? -solar : solar;
    int base = lunar ? 11 : 9;
    float tilt = dot(d.xz, L.xz) * at / 6371000.;
    vec3 direct = mix(airLight(base), airLight(base + 1), clamp(.5 + tilt / (2. * ICE_TILT), 0., 1.));
    float mu = clamp(dot(d, L), -1., 1.);
    float phase = .61 * iceAngular(mu, .63) + .16 * iceAngular(mu, .926)
                + .23 * iceAngular(mu, -.16);
    float shadow = iceShadow(uv, lod, weights, response, column, h, L);
    float trans = exp(-shadow);
    // Broaden a fraction of extinguished incident light, bounded by column depth.
    float diffuse = .055 * (1. - trans) * exp(-.27 * shadow);
    vec3 incoming = direct * lightingScale.x * (phase * trans + diffuse);
    incoming += airLight(4) * lightingScale.y * (.73 - .28 * column * (1. - h));
    float alpha = 1. - exp(-tau);
    return vec4(incoming * alpha, alpha);
}

// Return linear, premultiplied radiance and opacity, then the absorption
// centroid in blocks. The caller composites the same result for reflections.
vec4 iceVeil(vec3 d, float reach, out float distance) {
    distance = 0.;
    if (skyScale.x < 0. || reach <= 0.) return vec4(0.);
    float y = worldPosition.y - (ICE_ELEVATION - .5 * ICE_DEPTH);
    // The trip to the ice is independent of the support of the water
    // clipmap. Keep every real obstacle, including distant terrain.
    const float horizon = 102400.;
    if (reach == CLOUD_SKY) reach = horizon;
    vec2 span = vec2(0., reach);
    if (abs(d.y) > 1.e-7) {
        vec2 ends = (vec2(0., ICE_DEPTH) - y) / d.y;
        span = vec2(max(0., min(ends.x, ends.y)), min(reach, max(ends.x, ends.y)));
    } else if (y <= 0. || y >= ICE_DEPTH) {
        return vec4(0.);
    }
    if (span.y <= span.x) return vec4(0.);

    vec2 salt = vec2(uvec2(cloudSeed & 65535u, cloudSeed >> 16u)) / 65536.;
    float ds = span.y - span.x;
    float across = ds * length(d.xz);
    float cut = mix(span.y, span.x + min(.5 * ds, 1152.), smoothstep(1024., 2688., across));
    float at;
    vec4 gas = iceInterval(d, y / ICE_DEPTH, vec2(span.x, cut), salt, at);
    float moment = at * gas.a;
    if (span.y - cut > .001 && gas.a < .9999) {
        vec4 farIce = iceInterval(d, y / ICE_DEPTH, vec2(cut, span.y), salt, at);
        farIce *= 1. - gas.a;
        moment += at * farIce.a;
        gas += farIce;
    }
    if (gas.a < .0001) return vec4(0.);
    distance = moment / gas.a;
    gas.rgb = airPerspective(gas.rgb / gas.a, d, distance) * gas.a;
    return gas * (1. - smoothstep(42000., horizon, distance));
}
#endif
#endif
