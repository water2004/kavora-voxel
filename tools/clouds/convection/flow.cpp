// Single-threaded offline flow update. Velocities in voxels per step, axes Y, Z, X.
// State holds positive face velocities, water, sensible heat and liquid.
#include <algorithm>
#include <cmath>
#ifdef _WIN32
#define EXPORT extern "C" __declspec(dllexport)
#else
#define EXPORT extern "C"
#endif

using std::clamp;
using std::max;
using std::min;

struct Cell {
    float x, y, z, q, h, l, qmin, qmax;
};
struct Curl {
    float x, y, z, m;
};
static_assert(sizeof(Cell) == 8 * sizeof(float) && sizeof(Curl) == 4 * sizeof(float));
EXPORT int cloud_flow_abi() {
    return 5;
}

static inline float step(float lo, float hi, float v) {
    float t = clamp((v - lo) / (hi - lo), 0.f, 1.f);
    return t * t * (3 - 2 * t);
}

struct Wind {
    float x, z;
};
// Prescribed environmental wind is separate from the projected air motion.
// Both components are horizontal, varying only with altitude.
static inline Wind ambient(int y, float wind, float cap, float shear, float turn, float outflow,
                           float depth) {
    if (outflow > 0.f) {
        float lower = step(shear * cap, cap, float(y));
        float jet = depth > 0.f ? step(cap - depth, cap - .16f * depth, float(y))
                                : step(.71f * cap, cap, float(y));
        return {wind * (.035f + .48f * lower) + outflow * jet, turn * lower};
    }
    float lower = step(shear * cap, cap, float(y));
    float upper = step(.84f * cap, cap, float(y));
    return {wind * (.12f + .45f * lower + .38f * upper), turn * lower};
}

static inline float transition(int y, float cap, float depth) {
    if (depth > 0.f) {
        return step(cap - depth, cap - .32f * depth, float(y));
    }
    return step(cap - 23.f, cap - 8.f, float(y));
}

// Given the full state at the start of a timestep, phase-adjust the
// condensate, add buoyancy and target the stable layer. The pressure
// correction follows via a discrete cosine transform in the driver.
EXPORT void force(int n, Cell *a, float *div, Curl *rot, float cap, float inversion, float wind,
                  float strength, float entrain, float mixing, float shear, float turn,
                  float outflow, float detrain, int momentum, float depth) {
    int Y = n * n, Z = n;
    // Restore some vorticity lost to resampling. The added acceleration is
    // normalised grad(|curl u|) cross curl u. Boundary curl stays zero.
    for (int y = 1; y < n - 1; y++) {
        for (int z = 1; z < n - 1; z++) {
            for (int x = 1; x < n - 1; x++) {
                int i = y * Y + z * Z + x;
                float u = .5f * (a[i + Y].z - a[i - Y].z - a[i + Z].y + a[i - Z].y);
                float v = .5f * (a[i + Z].x - a[i - Z].x - a[i + 1].z + a[i - 1].z);
                float w = .5f * (a[i + 1].y - a[i - 1].y - a[i + Y].x + a[i - Y].x);
                rot[i] = {u, v, w, std::sqrt(u * u + v * v + w * w)};
            }
        }
    }
    for (int y = 0; y < n; y++) {
        // The summit approaches a neutral layer before encountering the
        // actual inversion. Suspended condensate there evaporates slowly.
        float cold = detrain * transition(y, cap, depth);
        float lid = step(cap - 8, cap + 5, float(y));
        float sat = .206f + .32f * std::exp(-float(y) / 19.f) + lid * inversion;
        float flow = .0007f * y + .12f * lid + .04f * step(cap - 20, cap, float(y));
        Wind plus = ambient(y + 1, wind, cap, shear, turn, outflow, depth);
        Wind minus = ambient(y - 1, wind, cap, shear, turn, outflow, depth);
        float du = .5f * (plus.x - minus.x), dw = .5f * (plus.z - minus.z);
        float dry = .166f + .42f * std::exp((6.f - float(y)) / 15.f);
        for (int z = 0; z < n; z++) {
            for (int x = 0; x < n; x++) {
                int i = y * Y + z * Z + x;
                Cell &c = a[i];
                if (x > 0 && z > 0 && y > 0 && x < n - 1 && z < n - 1 && y < n - 1) {
                    Curl o = rot[i];
                    float dx = rot[i + 1].m - rot[i - 1].m;
                    float dy = rot[i + Y].m - rot[i - Y].m;
                    float dz = rot[i + Z].m - rot[i - Z].m;
                    float coefficient = entrain * (1.f - .82f * cold) /
                                        std::sqrt(dx * dx + dy * dy + dz * dz + .001f);
                    c.x += (dy * o.z - dz * o.y) * coefficient;
                    c.y += (dz * o.x - dx * o.z) * coefficient;
                    c.z += (dx * o.y - dy * o.x) * coefficient;
                }
                // Liquid relaxes toward saturation. Evaporation removes heat.
                if (mixing > 0.f) {
                    // A strong saturated updraft can briefly overshoot the inversion.
                    float reach = clamp(c.l * c.y, 0.f, 3.f);
                    float stable = step(cap - 10, cap + 3, float(y) - 2.0f * reach);
                    if (cold > 0.f) {
                        float lid_top = step(cap - 5.f, cap + 1.f, float(y) - .55f * reach);
                        stable += cold * (lid_top - stable);
                    }
                    float capacity =
                        dry * (1.f - .45f * cold) * clamp(1.f + .17f * c.h, .91f, 1.4f) +
                        stable * inversion;
                    float delta = max(0.f, c.q - capacity) - c.l;
                    float cond = delta * (delta > 0 ? .46f : .64f - .54f * cold);
                    c.l += cond;
                    c.h += .79f * cond - .0035f * max(0.f, c.y) * min(1.f, 3.f * c.q);
                    c.y += (.101f * c.h + .049f * c.q - .074f * c.l) * strength * (1.f - stable);
                    c.y -= stable * (.51f * max(.0f, c.y) + .072f * c.q);
                    // The rising parcel carries the horizontal momentum of
                    // the slower lower layer into the faster ambient jet.
                    if (momentum) {
                        c.x += .012f * wind * c.q * (.35f + .65f * stable) - c.y * du;
                        c.z -= c.y * dw;
                    } else {
                        c.x += .012f * wind * c.q * (.35f + .65f * stable);
                    }
                    if (cold > 0.f) {
                        // Relax horizontal departures from the prescribed wind
                        // as the rising parcel joins the outgoing jet. Dampen
                        // vertical perturbations under the stable cap.
                        c.x *= 1.f - .16f * cold;
                        c.z *= 1.f - .16f * cold;
                        c.y *= 1.f - .078f * cold - .38f * cold * stable;
                        c.y -= cold * stable * .13f * min(1.f, c.q);
                    }
                } else {
                    float cond = .51f * (max(0.f, c.q - sat) - c.l);
                    c.l += cond;
                    c.h += cond * .65f;
                    c.y += (.118f * c.h + .041f * c.q - .083f * c.l) * strength * (1.f - lid);
                    c.y -= lid * (.46f * max(.0f, c.y) + .072f * c.q);
                    c.x += wind * c.q * flow;
                }
                if (x == n - 1) {
                    c.x = 0;
                }
                if (y == n - 1) {
                    c.y = 0;
                }
                if (z == n - 1) {
                    c.z = 0;
                }
                div[i] = c.x - (x ? a[i - 1].x : 0.f) + c.y - (y ? a[i - Y].y : 0.f) + c.z -
                         (z ? a[i - Z].z : 0.f);
            }
        }
    }
}

struct Stencil {
    int i;
    float ax, ay, az;
};
static inline Stencil neighborhood(int n, float x, float y, float z) {
    x = clamp(x, .0f, (float)n - 1.0001f);
    y = clamp(y, .0f, (float)n - 1.0001f);
    z = clamp(z, .0f, (float)n - 1.0001f);
    int ix = int(x), iy = int(y), iz = int(z);
    return {(iy * n + iz) * n + ix, x - ix, y - iy, z - iz};
}
static inline Cell mix(const Cell &a, const Cell &b, float f) {
    float t = 1.f - f;
    return {a.x * t + b.x * f, a.y * t + b.y * f, a.z * t + b.z * f,   a.q * t + b.q * f,
            a.h * t + b.h * f, a.l * t + b.l * f, min(a.qmin, b.qmin), max(a.qmax, b.qmax)};
}
static inline Cell interp(const Cell *data, int n, Stencil s) {
    const Cell *p = data + s.i;
    Cell a = mix(mix(p[0], p[1], s.ax), mix(p[n], p[n + 1], s.ax), s.az);
    p += n * n;
    Cell b = mix(mix(p[0], p[1], s.ax), mix(p[n], p[n + 1], s.ax), s.az);
    return mix(a, b, s.ay);
}

EXPORT void advect(int n, Cell *a, const float *p, Cell *temp, float wind, float cap, float shear,
                   float turn, float mixing, float outflow, float detrain, int momentum,
                   float depth) {
    // The forward pressure difference on positive faces and the backward
    // divergence in force() produce exactly the DCT operator in Python.
    int Y = n * n, Z = n;
    for (int y = 0; y < n; y++) {
        for (int z = 0; z < n; z++) {
            for (int x = 0; x < n; x++) {
                int i = y * Y + z * Z + x;
                Cell &c = a[i];
                if (x < n - 1) {
                    c.x -= p[i + 1] - p[i];
                }
                if (y < n - 1) {
                    c.y -= p[i + Y] - p[i];
                }
                if (z < n - 1) {
                    c.z -= p[i + Z] - p[i];
                }
                c.qmin = c.qmax = c.q;
            }
        }
    }
    for (int y = 0; y < n; y++) {
        Wind drift = ambient(y, wind, cap, shear, turn, outflow, depth);
        for (int z = 0; z < n; z++) {
            for (int x = 0; x < n; x++) {
                int i = y * Y + z * Z + x;
                const Cell &c = a[i];
                float vx = .5f * (c.x + (x ? a[i - 1].x : 0.f)) + drift.x;
                float vy = .5f * (c.y + (y ? a[i - Y].y : 0.f));
                float vz = .5f * (c.z + (z ? a[i - Z].z : 0.f)) + drift.z;
                if (mixing > 0.f && c.q > .005f) {
                    // Midpoint backtrace through rotating humid air. Sample each
                    // component on its staggered lattice, not on the cell centres.
                    float mx = x - .5f * vx, my = y - .5f * vy, mz = z - .5f * vz;
                    vx = interp(a, n, neighborhood(n, mx - .5f, my, mz)).x + drift.x;
                    vy = interp(a, n, neighborhood(n, mx, my - .5f, mz)).y;
                    vz = interp(a, n, neighborhood(n, mx, my, mz - .5f)).z + drift.z;
                }
                temp[i] = interp(a, n, neighborhood(n, x - vx, y - vy, z - vz));
            }
        }
    }
    // Correct reversible advection locally. Clamp moisture to the departure
    // cell extrema. Keep total water >= condensate after evaporation.
    for (int y = 0; y < n; y++) {
        float cold = detrain * transition(y, cap, depth);
        Wind drift = ambient(y, wind, cap, shear, turn, outflow, depth);
        for (int z = 0; z < n; z++) {
            for (int x = 0; x < n; x++) {
                int i = y * Y + z * Z + x;
                Cell c = a[i], b = temp[i];
                if (mixing > 0.f && b.qmax > .0001f) {
                    float vx = .5f * (b.x + (x ? temp[i - 1].x : 0.f)) + drift.x;
                    float vy = .5f * (b.y + (y ? temp[i - Y].y : 0.f));
                    float vz = .5f * (b.z + (z ? temp[i - Z].z : 0.f)) + drift.z;
                    Cell back = interp(temp, n, neighborhood(n, x + vx, y + vy, z + vz));
                    b.q = clamp(b.q + .45f * (c.q - back.q), b.qmin, b.qmax);
                    b.l = max(0.f, b.l + .44f * (c.l - back.l));
                    b.h = clamp(b.h + .31f * (c.h - back.h), -.55f, 2.f);
                    // Limited velocity correction to retain overturning
                    // eddies that would otherwise diffuse in the predictor.
                    if (momentum) {
                        float keep = .135f * (1.f - .82f * cold);
                        b.x += clamp(keep * (c.x - back.x), -.065f, .065f);
                        b.y += clamp(keep * (c.y - back.y), -.065f, .065f);
                        b.z += clamp(keep * (c.z - back.z), -.065f, .065f);
                    }
                    // Unresolved mixing with dry air cools the exposed flank.
                    float dilution = mixing * (1.f - .67f * cold) *
                                     clamp(2.f * (b.qmax - b.qmin - .02f), 0.f, .85f);
                    b.q *= 1.f - .03f * dilution;
                    b.h -= .05f * dilution * b.l;
                } else if (b.qmax > .0001f) {
                    Cell back = interp(
                        temp, n, neighborhood(n, x + c.x + drift.x, y + c.y, z + c.z + drift.z));
                    b.q = clamp(b.q + .43f * (c.q - back.q), b.qmin, b.qmax);
                    b.l = max(0.f, b.l + .36f * (c.l - back.l));
                    b.h = clamp(b.h + .22f * (c.h - back.h), -.55f, 2.f);
                }
                b.x *= .986f;
                b.y *= .986f;
                b.z *= .986f;
                b.h *= .968f;
                if (cold > 0.f) {
                    // Anisotropic eddy mixing in the horizontal outflow.
                    // Read only from the immutable advected state. A convex
                    // stencil with mirrored boundaries cannot introduce new
                    // extrema or inject moisture into a uniformly dry layer.
                    Cell east = temp[i + (x < n - 1 ? 1 : 0)];
                    Cell west = temp[i - (x ? 1 : 0)];
                    Cell north = temp[i + (z < n - 1 ? Z : 0)];
                    Cell south = temp[i - (z ? Z : 0)];
                    float dx = .125f * cold, dz = .083f * cold;
                    float rest = 1.f - 2.f * (dx + dz);
                    b.q = rest * b.q + dx * (east.q + west.q) + dz * (north.q + south.q);
                    b.l = rest * b.l + dx * (east.l + west.l) + dz * (north.l + south.l);
                    b.h = rest * b.h + dx * (east.h + west.h) + dz * (north.h + south.h);
                }
                b.q *= .993f + .005f * cold;
                if (momentum) {
                    b.h -= .79f * max(0.f, b.l - b.q);
                }
                b.l = min(b.q, b.l);
                a[i] = b;
            }
        }
    }
}
