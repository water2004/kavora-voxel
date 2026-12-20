#ifndef KAVORA_HIGH_ICE_GLSL
#define KAVORA_HIGH_ICE_GLSL

const float ICE_ELEVATION = 5504.;
const float ICE_TILT = .0062;

#ifdef BAKE_CIRRUS
// Store the direct irradiance at the two ends of the useful twilight arc.
// Both camera and reflection interpolate the same irradiance from skyView.
void iceBeams(uint i, float sy, float rain) {
    if (i < 9u || i > 12u) return;
    bool moon = i >= 11u;
    float mu = (moon ? -sy : sy) + (((i & 1u) != 0u) ? -ICE_TILT : ICE_TILT);
    vec3 flux = moon ? FLUX_M * smoothstep(.074, .14, -sy) : FLUX_S;
    imageStore(skyViewOut, ivec2(int(i), 0),
               vec4(flux * beamAt((ICE_ELEVATION - 63.) * .001, mu, rain), 1.));
}
#else

layout(binding=90) uniform sampler2DArray iceFields;
const float ICE_RADIUS = 6371000.;
const float ICE_HORIZON = 102400.;
// Two overlapping distributions of the precipitating crystals and the
// source populations. Each vec2 holds the base altitude and full thickness.
const vec2 ICE_FALL = vec2(5320., 232.);
const vec2 ICE_HEAD = vec2(5468., 224.);

vec2 iceAxes(vec2 v) {
    return vec2(dot(v, vec2(.8, .6)), dot(v, vec2(-.6, .8)));
}

float iceAngular(float mu, float g) {
    float r = inversesqrt(1. + g * (g - 2. * mu));
    return (1. - g * g) * (.07957747155 * r) * r * r;
}

// Parabolic correction for the horizon relative to the tangent at the
// viewer, using the same planet as the atmosphere. Solve mu*t+k*t*t=dy.
// q avoids cancellation at a height boundary. If the lower surface is
// missed, its two roots coalesce at closest approach.
vec2 iceRoots(float mu, float k, float dy) {
    float det = mu * mu + 4. * k * dy;
    if (det <= 0.) return vec2(-.5 * mu / k);
    float q = -.5 * (mu + (mu < 0. ? -sqrt(det) : sqrt(det)));
    float a = q / k;
    float b = -dy / q;
    return vec2(min(a, b), max(a, b));
}

// The two monotone branches remain separate at tangency. Splitting here
// avoids losing a distant upward crossing as a downward ray grazes a bank.
vec4 iceBounds(vec2 deck, float mu, float k, float reach) {
    float dy = deck.x - worldPosition.y;
    vec2 lo = iceRoots(mu, k, dy);
    vec2 hi = iceRoots(mu, k, dy + deck.y);
    return clamp(vec4(hi.x, lo.x, lo.y, hi.y), 0., reach);
}

struct IceLight {
    vec2 sun;
    vec3 beamA;
    vec3 beamB;
    vec3 sky;
    float phase;
    float tilt;
    float below;
    float inverseY;
};

struct IceBank {
    vec3 source;
    float opacity;
    float distance;
};

IceBank noIce() {
    return IceBank(vec3(0.), 0., 0.);
}

// Alpha compositing using the expected foreground in overlap. The short
// transition covers the case where both populations surround the observer.
IceBank joinIce(IceBank a, IceBank b, float halfSpan) {
    float order = smoothstep(-halfSpan, halfSpan, b.distance - a.distance);
    float wa = 1. - b.opacity * (1. - order);
    float wb = 1. - a.opacity * order;
    float opacity = a.opacity * wa + b.opacity * wb;
    float moment = a.distance * a.opacity * wa + b.distance * b.opacity * wb;
    return IceBank(a.source * wa + b.source * wb, opacity, moment / max(opacity, 1.e-8));
}

// q=140[h(1-h)]^3. Four nodes integrate the profile and its first moment
// exactly along an uncurved ray. At grazing angles they also sample height
// curvature. No density texture is read for this scalar quadrature.
vec3 iceMass(vec2 span, vec2 deck, float mu, float k) {
    const vec4 u = vec4(.0694318442, .3300094782, .6699905218, .9305681558);
    const vec4 w = vec4(.1739274226, .3260725774, .3260725774, .1739274226);
    float ds = span.y - span.x;
    vec4 t = span.x + ds * u;
    vec4 h = clamp(((worldPosition.y - deck.x) + t * (mu + k * t)) / deck.y, 0., 1.);
    vec4 f = h * (1. - h);
    vec4 q = w * f * f * f;
    float total = dot(q, vec4(1.));
    float at = span.x + ds * dot(q, u) / max(total, 1.e-15);
    float localH = clamp(((worldPosition.y - deck.x) + at * (mu + k * at)) / deck.y, 0., 1.);
    return vec3(140. * total * ds / deck.y, at, localH);
}

// R is the upper seed head, G the crystal fallstreak, B a second
// population nucleated in moist updraft cells. Evaluate the 2022 type
// blend and coverage response separately on the two physical populations.
vec3 iceMix(vec3 w, bool upper) {
    if (upper) return vec3(dot(w, vec3(.95, .72, .26)), 0., 0.);
    return vec3(0., dot(w, vec3(.96, .68, .06)), dot(w, vec3(.02, .34, 1.)));
}

float iceColumn(vec3 morphology, vec3 family, vec2 response) {
    return quality.ice_density * response.y * pow(clamp(dot(morphology, family), 0., 1.), response.x);
}

// For q above, the surviving mass above horizontal level h equals
// r^4*(35-84*r+70*r^2-20*r^3). Its own first moment gives the location
// of the beam sample. The lower bank can therefore receive shade from
// the actual feeder above it even when that feeder is outside the view.
float iceOcclusion(vec2 uv, vec2 axis, vec3 family, vec2 response, float lod,
                   float invY, float height, vec2 deck, float shift) {
    float h = clamp((height - deck.x) / deck.y, 0., 1.);
    float r = 1. - h;
    float f = 35. + r * (-84. + r * (70. - 20. * r));
    float r2 = r * r;
    float h2 = h * h;
    float z = .5 + 17.5 * h2 * h2 / f;
    float delta = max(0., deck.x - height + deck.y * z);
    vec2 dp = axis * (delta * invY);
    float mip = max(lod, log2(max(1., delta * invY / 176.)));
    vec3 field = textureLod(iceFields, vec3(uv + (dp + vec2(shift, 0.)) / 16384., 0.), mip).rgb;
    return r2 * r2 * f * invY * iceColumn(field, family, response);
}

IceBank iceSection(vec3 d, float k, vec2 span, bool upper, vec2 salt, IceLight sun) {
    vec2 deck = upper ? ICE_HEAD : ICE_FALL;
    vec3 band = iceMass(span, deck, d.y, k);
    if (band.x < 1.e-5) return noIce();
    float at = band.y;
    float h = band.z;
    float height = deck.x + deck.y * h;
    float along = (span.y - span.x) * length(d.xz);
    float pitch = 1.4 * at / (max(1., float(screen.y)) * viewMagnification());
    float area = max(pitch * inversesqrt(max(.085, abs(d.y + 2. * k * at))),
                     along * mix(.023, .083, smoothstep(1350., 9700., along)));
    float lod = log2(max(1., area / 16.));
    vec2 travel = iceAxes(d.xz) * at;
    vec2 material = icePhaseUV.xy + travel / 16384. + salt.yx;
    vec2 climate = icePhaseUV.zw + travel / 98304.;
    const uvec2 skew = uvec2(53u, 71u);
    uvec2 cell = (uvec2(viewOrigin.xz) * skew) & uvec2(0x03ffffffu);
    vec2 skewUV = (vec2(cell) + vec2(skew) * (eye.xz + d.xz * at)) / 67108864.;
    vec4 front = textureLod(iceFields, vec3(climate + salt + skewUV, 1.), max(0., lod - 2.58496));
    vec2 regionUV = mat2(6., -8., 8., 6.) * climate + salt.yx + skewUV;
    vec4 region = textureLod(iceFields, vec3(regionUV, 1.), lod + .74);
    vec2 uv = material + .49 * (front.ba - .5) + .051 * (region.ba - .5);
    float shear = 46. * (h - .5);
    vec4 pattern = textureLod(iceFields, vec3(uv + vec2(shear / 16384., 0.), 0.), lod);

    float wet = clamp(.74 * weather + .26 * thunderLevel, 0., 1.);
    float kind = .34 + 1.26 * (front.g - .31) + .53 * (region.g - .31);
    float u = mix(clamp(kind, 0., 1.), .5, .42 * wet);
    float cover = clamp(.648 + .42 * (region.r - .651) + .80 * (front.r - .651)
                        + .106 * wet + .21 * (cloudCover() - 1.), 0., .94);
    vec3 w = max(vec3(1. - 2. * u, 1. - abs(2. * u - 1.), 2. * u - 1.), vec3(0.));
    vec2 response = vec2(1.9 - 1.8 * cover, .727 * min(1., 2. * cover * cover * cover));
    vec3 family = iceMix(w, upper);
    float column = iceColumn(pattern.rgb, family, response);
    float tau = column * band.x;
    if (tau < .00002) return noIce();

    // Narrow filaments follow the physical material coordinates. Larger
    // cell populations retain round tops and a gentler concentration field.
    float footprint = max(1.16 * area, min(.034 * along, pitch + .020 * along));
    float contrast = .52 * (pattern.a - .5);
    if (footprint < 61.) {
        vec2 p = material + vec2(shear, upper ? 40. : -37.) / 16384.;
        vec2 wave = 3. * p + salt + vec2(.29, -.51);
        float fine = textureLod(iceFields, vec3(wave, 0.), log2(max(1., footprint * (3. / 16.)))).a;
        contrast += .81 * (1. - smoothstep(13., 61., footprint)) * (fine - .5);
        if (footprint < 12.) {
            wave = 7. * p + salt.yx + vec2(.36, .68);
            fine = textureLod(iceFields, vec3(wave, 0.), log2(max(1., footprint * (7. / 16.)))).a;
            contrast += .48 * (1. - smoothstep(4., 12., footprint)) * (fine - .5);
        }
    }
    tau *= 1. + clamp(contrast * quality.ice_detail * (1. - .46 * family.b), -.78, .78);

    float transmittance = exp(-tau);
    float alpha = 1. - transmittance;
    // Expected first extinction in *optical* coordinates. A long opaque
    // chord in a nearly horizontal bank should be seen at the near side,
    // rather than halfway to the horizon. The square root compensates
    // for the slow onset of density on a complete entrance ramp.
    float z = tau < .035 ? .5 - tau / 12. : 1. / tau - transmittance / alpha;
    float f = clamp(2. * z, 0., 1.);
    float dh = (span.y - span.x) * abs(d.y + k * (span.y + span.x)) / deck.y;
    float first = mix(span.x, at, mix(f, sqrt(f), smoothstep(.14, .80, dh)));

    // Each source samples its own integrated light column. Falling crystals
    // also receive the shadow of the higher crystals from which they came.
    float shadow = iceOcclusion(uv, sun.sun, family, response, lod, sun.inverseY,
                                height, deck, shear);
    if (!upper) shadow += iceOcclusion(uv, sun.sun, iceMix(w, true), response, lod,
                                       sun.inverseY, height, ICE_HEAD, 0.);
    float direct = exp(-shadow);
    vec3 flux = mix(sun.beamA, sun.beamB, clamp(.5 + sun.tilt * first, 0., 1.));
    // Isotropized fraction of light lost from the solar beam. The lower
    // hemisphere contributes reflected daylight from land and water clouds.
    float multiple = .082 * (1. - exp(-.94 * shadow - .64 * column)) / (1. + .34 * shadow);
    float bounce = quality.cloud_bounce * sun.below * (.18 + .10 * cover) * exp(-.33 * column * h);
    vec3 energy = flux * (sun.phase * direct + multiple + bounce);
    energy += sun.sky * (.86 - .20 * column * (1. - h));
    return IceBank(energy * alpha, alpha, first);
}

IceBank icePopulation(vec4 bounds, vec3 d, float k, bool upper, vec2 salt, IceLight sun) {
    bool descends = bounds.y - bounds.x > .001;
    bool rises = bounds.w - bounds.z > .001;
    if (!(descends || rises)) return noIce();
    // A downward ray may traverse both sides of the tangent. Splitting
    // only when exactly one side exists makes the foreground disappear
    // as the vanishingly short incoming half enters the integration.
    int arcs = descends && rises ? 2 : 1;
    IceBank gas = noIce();
    for (int i = 0; i < arcs; ++i) {
        vec2 span = (i == 0 && descends) ? bounds.xy : bounds.zw;
        float len = span.y - span.x;
        float limit = mix(380., 1280., smoothstep(120., 2200., span.x));
        float split = smoothstep(.86 * limit, 2.15 * limit, len * length(d.xz));
        split *= 1. - smoothstep(2600., 6000., span.x);
        float cut = mix(span.y, span.x + min(.5 * len, limit), split);
        IceBank bank = iceSection(d, k, vec2(span.x, cut), upper, salt, sun);
        if (span.y - cut > .001 && bank.opacity < .9999) {
            IceBank tail = iceSection(d, k, vec2(cut, span.y), upper, salt, sun);
            bank = joinIce(bank, tail, .01);
        }
        if (i == 0) gas = bank;
        else gas = joinIce(gas, bank, .01);
        if (gas.opacity > .9999) break;
    }
    return gas;
}


vec4 iceVeil(vec3 d, float reach, out float distance) {
    distance = 0.;
    if (quality.clouds==0. || quality.ice_density==0. || reach <= 0.) return vec4(0.);
    if (reach == CLOUD_SKY) reach = ICE_HORIZON;
    float k = max(1.e-12, .5 * dot(d.xz, d.xz) / ICE_RADIUS);
    vec4 fall = iceBounds(ICE_FALL, d.y, k, reach);
    vec4 head = iceBounds(ICE_HEAD, d.y, k, reach);
    vec4 support = vec4(fall.yw - fall.xz, head.yw - head.xz);
    if (all(lessThanEqual(support, vec4(.001)))) return vec4(0.);

    bool lunar = solar.y < -.074;
    vec3 L = lunar ? -solar : solar;
    int base = lunar ? 11 : 9;
    float mu = clamp(dot(d, L), -1., 1.);
    IceLight sun;
    sun.sun = iceAxes(L.xz);
    sun.sky = airLight(4) * quality.sky_light;
    sun.beamA = airLight(base) * quality.sun;
    sun.beamB = airLight(base + 1) * quality.sun;
    sun.phase = .53 * iceAngular(mu, .62) + .13 * iceAngular(mu, .912)
              + .34 * iceAngular(mu, -.20);
    sun.tilt = dot(d.xz, L.xz) / (ICE_RADIUS * (2. * ICE_TILT));
    sun.inverseY = 1. / max(.085, L.y);
    sun.below = (.5 - .5 * d.y) * max(0., L.y) * .31830988618;
    vec2 salt = vec2(uvec2(cloudSeed & 65535u, cloudSeed >> 16u)) / 65536.;
    IceBank lower = icePopulation(fall, d, k, false, salt, sun);
    IceBank upper = icePopulation(head, d, k, true, salt, sun);
    IceBank gas = joinIce(lower, upper, 60.);
    if (gas.opacity < .0001) return vec4(0.);
    distance = gas.distance;
    vec3 rgb = airPerspective(gas.source / gas.opacity, d, distance);
    return vec4(rgb, 1.) * (gas.opacity * (1. - smoothstep(42000., ICE_HORIZON, distance)));
}
#endif
#endif
