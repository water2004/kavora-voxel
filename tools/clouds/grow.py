"""Bake an original library of moist convection snapshots.

The fluid uses voxel units. The renderer assigns a separate world size to
each asset. Axis order is height, world Z, world X. The four groups of eight
are low fragments, fair cumulus, congestus, and anvil-bearing storms.

R stores the profile, G the density scale and B the detail type. Decode
32*A as the approximate interior distance in source texels for lighting.
Space skipping uses a separate distance field over the placed clouds.

Bake with python tools/clouds/grow.py OUTPUT.gz --jobs 2 and validate with
python tools/clouds/grow_check.py OUTPUT.gz. NumPy and SciPy are required.
"""

import argparse
import gzip
import hashlib
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

import numpy as np
from scipy import fft, ndimage as nd

SIDE = 64
COUNT = 32


def ramp(lo, hi, v):
    t = np.clip((v - lo) / (hi - lo), 0, 1)
    return t * t * (3 - 2 * t)


def noise(rng, n, side):
    a = rng.standard_normal((n,) * 3, dtype=np.float32)
    return nd.zoom(a, side / n, order=3, mode="reflect")


def center(v, axis):
    return 0.5 * (v + np.roll(v, 1, axis=axis))


def confine(v):
    # Recover small rolls lost to semi-Lagrangian interpolation. This term
    # points tangent to surfaces of constant vorticity magnitude.
    def curl(i, j):
        return np.gradient(v[j], axis=i) - np.gradient(v[i], axis=j)

    w = np.stack((curl(1, 2), curl(2, 0), curl(0, 1)))
    n = np.stack(np.gradient(np.sqrt(np.sum(w * w, axis=0))))
    n /= np.sqrt(np.sum(n * n, axis=0) + 0.00025)
    return np.cross(n, w, axis=0)


class Fluid:
    """Moist Boussinesq flow with a Neumann pressure projection."""

    def __init__(self, side):
        self.cell = np.indices((side,) * 3, np.float32)
        self.velocity = np.zeros_like(self.cell)
        self.heat, self.water, self.drops = np.zeros_like(self.cell)
        k = 2 * (np.cos(np.arange(side, dtype=np.float32) * np.pi / side) - 1)
        laplacian = k[:, None, None] + k[None, :, None] + k[None, None, :]
        laplacian[0, 0, 0] = 1
        self.inverse = 1 / laplacian
        self.inverse[0, 0, 0] = 0

    def project(self):
        # The backward difference on positive face speeds is the negative adjoint
        # of the forward pressure gradient including at the walls.
        div = np.zeros_like(self.water)
        for i, v in enumerate(self.velocity):
            v.swapaxes(0, i)[-1] = 0
            div += v - np.roll(v, 1, axis=i)
        p = fft.idctn(fft.dctn(div) * self.inverse)
        for i, v in enumerate(self.velocity):
            v.swapaxes(0, i)[:-1] -= np.diff(p, axis=i).swapaxes(0, i)

    def advance(self, cap, wind):
        y = self.cell[0]
        v = self.velocity
        # Stop vertical motion in the stable layer. Dry entrained air
        # evaporates suspended droplets and absorbs latent heat.
        lid = ramp(cap - 5, cap + 3, y)
        saturation = 0.205 + 0.2 * np.exp(-y / 12) + 0.38 * lid
        equilibrium = np.maximum(0, self.water - saturation)
        change = 0.64 * (equilibrium - self.drops)
        self.drops += change
        self.heat += change * 0.62
        f = confine(np.stack([center(a, i) for i, a in enumerate(v)]))
        for i, a in enumerate(v):
            a += 0.18 * (f[i] + np.roll(f[i], -1, axis=i))
        v[0] += (0.14 * self.heat + 0.06 * self.water - 0.09 * self.drops) * (1 - lid)
        v[0] -= lid * (0.57 * np.maximum(v[0], 0) + 0.10 * self.water)
        v[2] += wind * (0.004 * y + lid * 0.46) * self.water
        self.project()
        flow = np.stack([center(a, i) for i, a in enumerate(v)])
        depart = self.cell - flow

        def move(a):
            return nd.map_coordinates(a, depart, order=1, mode="nearest", prefilter=False)

        for a in v:
            a[:] = move(a) * 0.986
        self.heat = move(self.heat) * 0.963
        # Bounded MacCormack correction on total water recovers sub-cell
        # tendrils without injecting moisture into completely dry air.
        water = move(self.water)
        back = nd.map_coordinates(water, self.cell + flow, order=1, mode="nearest")
        correction = 0.42 * (self.water - back)
        self.water = np.clip(water + np.clip(correction, -0.6 * water, 0.6 * water), 0, 1.6) * 0.985
        self.drops = np.minimum(move(self.drops), self.water)


def sources(rng, cell, family, duration, perturb):
    # A narrow core and broad peripheral feeds. Organise the feeders into
    # preferred directions instead of distributing them around a circle.
    y, z, x = cell[:, :15]
    mask = perturb[:15]
    count = (21, 22, 19, 21)[family]
    cx = (32, 32, 32, 26)[family] + rng.uniform(-3.0, 3.0)
    cz = 32 + rng.uniform(-4.0, 4.0)
    radii = (19, 16, 14, 13)[family]
    strength = (1.0, 1.14, 1.23, 1.2)[family]
    phase = rng.uniform(-np.pi, np.pi)
    centres = [(cx, cz)]
    for j in range(count):
        if j == 0:
            u, v = cx, cz
            w = (3.7, 4.6, 4.4, 4.9)[family]
            start, power = 0, strength
        elif j < 6:
            angle = phase + j * 2.40 + rng.uniform(-0.7, 0.7)
            r = radii * rng.uniform(0.51, 1.12)
            u, v = cx + r * np.cos(angle), cz + r * np.sin(angle)
            centres.append((u, v))
            w = rng.uniform(3.0, 4.1)
            start = int(duration * rng.uniform(0.14, 0.46))
            power = strength * rng.uniform(0.72, 0.99)
        else:
            origin = rng.integers(0, len(centres))
            angle = rng.uniform(-np.pi, np.pi)
            r = rng.uniform(3.5, 8.0)
            u = centres[origin][0] + r * np.cos(angle)
            v = centres[origin][1] + r * np.sin(angle)
            w = rng.uniform(2.25, 3.4)
            start = int(duration * rng.uniform(0.25, 0.84))
            power = strength * rng.uniform(0.58, 0.93)
        if family == 0:
            v = 32 + (v - 32) * 0.65
        d = ((x - u) ** 2 + (z - v) ** 2) / w**2 + ((y - rng.uniform(6.5, 8.5)) / 3.5) ** 2
        s = ramp(1.72, 0.03, d - 0.32 * mask)
        yield s, start, rng.uniform(0, 6.28), rng.uniform(0.26, 0.66), power


# The pressure solve cannot resolve small, short-lived eddies. Transport the
# simulated water through local toroidal rolls on active, entraining lobes.
# With axial coordinate s and radius r, the axisymmetric streamfunction
# 1/2 U r^2 exp(-r^2 - b s^2) gives the divergence-free velocity
# U exp(-r^2-b s^2) [(1-r^2) axis + b s radial]. The return flow draws
# adjacent air into grooves between the updrafts.
def overturn(rng, cell, water, lift, family, radius):
    y = cell[0]
    wet = nd.gaussian_filter(water, 1.1)
    grad = np.array(np.gradient(-wet))
    g = np.linalg.norm(grad, axis=0)
    normals = grad / np.maximum(g, 0.0001)
    eligible = (wet > 0.1) & (wet < 0.48) & (g > 0.018) & (y > 8) & (normals[0] > -0.15)
    seeds = np.column_stack(np.nonzero(eligible))
    exposure = (0.17 + 0.58 * ramp(0.01, 1.6, lift) + 0.38 * ramp(0.02, 0.28, g))[eligible]
    rank = rng.exponential(size=len(exposure)) / exposure
    velocity = np.zeros_like(cell)
    available = np.ones_like(wet, dtype=bool)
    spacing = 1.22
    for seed in seeds[rank.argsort()]:
        pos = tuple(seed)
        if not available[pos]:
            continue
        rad = radius * rng.uniform(0.75, 1.25)
        axis = 0.73 * normals[(slice(None), *pos)] + rng.uniform(-0.24, 0.24, 3)
        axis[0] += 0.54
        axis = np.asarray(axis / np.linalg.norm(axis), dtype=np.float32)
        speed = rad * rng.uniform(0.56, 1.01)
        if family == 3:
            speed *= 1.0 - 0.74 * ramp(40.0, 52.0, seed[0])
        length = rng.uniform(1.18, 1.84)
        region = tuple(slice(max(0, int(s - rad * 2.9)), int(s + rad * 2.9) + 1) for s in seed)
        delta = (cell[(slice(None), *region)] - seed.astype(np.float32)[:, None, None, None]) / rad
        axis = axis[:, None, None, None]
        axial = np.sum(delta * axis, axis=0)
        r2 = np.sum(delta * delta, axis=0) - axial * axial
        available[region] &= r2 + axial * axial > spacing * spacing
        axial += 0.23
        scale = np.exp(-r2 - length * axial * axial)
        v = axis * (1 - r2) + length * axial * (delta - axis * (axial - 0.23))
        velocity[(slice(None), *region)] += v * (speed * scale)
    # Follow trajectories back through the roll field. Transporting the
    # scalar once with this map preserves more detail than repeated resampling.
    coords = cell.copy()
    for _ in range(4):
        coords -= np.stack([nd.map_coordinates(a, coords, order=1) for a in velocity]) * 0.25
    wet = nd.map_coordinates(water, coords, order=3)
    lift = nd.map_coordinates(lift, coords, order=1)
    return np.maximum(wet, 0.0), lift + 0.22 * velocity[0]


def blooms(rng, cell, water, lift, family):
    for radius in (5.7, 3.3):
        water, lift = overturn(rng, cell, water, lift, family, radius)
    high = nd.gaussian_filter(water**2, 0.94) ** 0.5
    water = np.maximum(water, high * 0.78 * ramp(12.0, 28.0, cell[0]))
    floor = nd.gaussian_filter(water[6:19].max(axis=0), 3.7)
    cover = ramp(0.070, 0.61, floor)
    # The fluctuating condensation level is shared by nearby thermals.
    # Source strength limits the shelf so dry slots remain open.
    terrain = noise(rng, 11, SIDE)
    bed = cell[0] + terrain * 0.8 + 0.54 * noise(rng, 17, SIDE)
    shelf = ramp(7, 10, bed) * ramp(17.0, 11.0, bed + terrain * 1.25)
    water = np.maximum(water, shelf * cover * 0.42)
    water *= ramp(5.0, 10.0, bed)
    return water, lift


def grow(index):
    rng = np.random.default_rng(81283 + 127 * index)
    family = index // 8
    n = SIDE
    f = Fluid(n)
    y, z, x = f.cell
    gust = noise(rng, 9, n)
    perturb = 0.84 * gust + 0.46 * noise(rng, 23, n)
    cap = (25, 48, 60, 48)[family] + rng.uniform(-2, 2)
    wind = rng.uniform(0.07, 0.16) if family == 3 else rng.uniform(-0.07, 0.09)
    duration = (21, 22, 30, 46)[family] + index % 5
    pulses = list(sources(rng, f.cell, family, duration, perturb))
    for i, a in enumerate(f.velocity):
        a[:] = noise(rng, 12, n) * 0.4 + noise(rng, 29, n) * 0.12
    for t in range(duration):
        for src, start, phase, freq, power in pulses:
            if t < start:
                continue
            pulse = 0.77 + 0.23 * np.cos(phase + (t - start) * freq)
            emission = src * (pulse * power)
            f.water[:15] = np.maximum(f.water[:15], emission * 1.4)
            f.heat[:15] = np.maximum(f.heat[:15], emission * 1.27)
            a = f.velocity[0, :15]
            a += emission * (0.84 - 0.48 * a)
        f.advance(cap, wind)

    # Keep the cloud base ragged and preserve separated flanks.
    liquid = f.drops * ramp(6, 11, y + 0.9 * perturb) * ramp(n - 1, n - 6, y)
    for a in (x, z):
        liquid *= ramp(1, 7, a) * ramp(n - 2, n - 8, a)
    coords = f.cell.copy()
    coords[0] += 0.7 * perturb
    coords[1] += 1.15 * noise(rng, 11, n)
    coords[2] += 1.15 * noise(rng, 10, n)
    if family == 3:
        coords[2] -= ramp(24, 50, y) * (y - 24) * 0.15
    liquid = nd.map_coordinates(liquid, coords, order=1)
    lift = nd.map_coordinates(f.velocity[0], coords, order=1)
    subgrid = np.random.default_rng(701128 + index * 289)
    liquid, lift = blooms(subgrid, f.cell, liquid, lift, family)
    # Reset the stream so the count of accepted eddies does not change
    # the proportions chosen for the enclosing volume.
    shape_rng = np.random.default_rng(701128 + index * 289)
    return encode(f.cell, liquid, lift, family, shape_rng)


def fit_grid(cell, liquid, family, rng):
    # Place the dense rising cores inside the apron. Thin evaporating tips
    # may fade out beyond it. A monotonic vertical map leaves the base
    # fixed while lifting the shoulders and compressing the capping layer.
    n = SIDE
    bounds = nd.find_objects((liquid > 0.135).astype(np.uint8))
    if not bounds:
        raise ValueError("empty thermal")
    box = bounds[0]
    width = np.array([s.stop - s.start for s in box], dtype=np.float32)
    middle = np.array([(s.start + s.stop - 1) * 0.5 for s in box], dtype=np.float32)
    width[1:] = np.maximum(width[1:], 0.75 * max(width[1:]))
    y, z, x = (cell - (n - 1) * 0.5) / (n - 10)
    h = np.clip(y + 0.5, 0, 1)
    flux = rng.uniform(0.78, 1.13)
    y = y - (0.10, 0.46, 0.41, 0.08)[family] * flux * h**2 * (1 - h)
    if family == 3:
        # Outflow spreads along the prevailing wind over the narrower
        # inflow column, with a tongue of ice lifted beyond the core.
        outflow = rng.uniform(0.58, 0.69)
        flow = ramp(outflow, outflow + 0.23, h)
        ice = rng.uniform(0.13, 0.33)
        main_width = 1.0 - ice + 0.12 * ramp(0.37, 0.17, h)
        lean = 0.1 + 0.18 * ice
        x = (x + (0.06 + 0.12 * ice) - lean * flow) / (main_width + ice * flow)
        z = z / (main_width + 0.04 + 0.76 * ice * flow)
    elif family > 0:
        overhang = rng.uniform(0.0, 0.16)
        foot = rng.uniform(0.07, 0.19)
        shoulder = ramp(0.35, 0.78, h)
        core = 1.0 - 0.095 * ramp(0.25, 0.50, h) + overhang * shoulder
        x = x / (core + foot * ramp(0.40, 0.19, h))
        z = z / (core + foot * ramp(0.39, 0.16, h))
    return np.array([a * w + b for a, w, b in zip([y, z, x], width, middle)], dtype=np.float32)


def encode(cell, liquid, lift, family, rng):
    y, z, x = cell
    coords = fit_grid(cell, liquid, family, rng)
    q = nd.map_coordinates(liquid, coords, order=1)
    lift = nd.map_coordinates(lift, coords, order=1)
    # Areas of descending air break up the attachment to the cloud base.
    up = nd.gaussian_filter(lift, 0.85)
    shelf = 1.0 - ramp(11, 27, y)
    thick = nd.gaussian_filter(q, (0.65, 2.6, 2.6))
    wisp = ramp(-0.16, 0.19, q - thick + 0.10 * up)
    q *= 1.0 + shelf * (0.72 * wisp - 0.56)
    q *= 1.0 - 0.32 * shelf * ramp(0.84, -0.43, up)
    q *= 1.0 + 0.16 * ramp(25, 51, y)
    mask = q > 0.073
    inside = nd.distance_transform_edt(mask)
    outside = nd.distance_transform_edt(~mask)
    dist = inside - outside
    edge = nd.gaussian_filter(dist - 0.5 * np.sign(dist), 0.53)
    density = ramp(0.022, 0.85, nd.gaussian_filter(q, 0.76)) ** 0.51
    profile = ramp(-3.85, 6.0, edge + 2.14 * density) * (0.74 + 0.26 * density)
    kind = ramp(-0.04, 1.42, up * 0.38 + density * 0.64 + 0.83 * ramp(13.0, 31.0, y) - 0.37)
    if family == 3:
        kind *= 1.0 - 0.55 * ramp(46.0, 56.0, y)
    if family == 0:
        kind *= 0.58
    apron = np.minimum(
        np.minimum(y, 63 - y), np.minimum(np.minimum(x, 63 - x), np.minimum(z, 63 - z))
    )
    profile *= ramp(1.0, 5.0, apron)
    # R is truncated to UNORM8. The first nonzero code starts at 1/255
    # in the unquantized profile. Measure separately within each template.
    support = np.clip(profile, 0, 1) * 255 >= 1
    interior = nd.distance_transform_edt(support)
    depth = np.clip((interior - 0.5) / 32, 0, 1)
    channels = np.stack([profile, density, kind * (profile > 0), depth], axis=-1)
    atlas = np.clip(channels, 0, 1) * 255
    atlas[..., 3] = np.floor(atlas[..., 3] + 0.5)
    return atlas.astype(np.uint8)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--jobs", type=int, default=2)
    parser.add_argument(
        "--inspect",
        type=int,
        nargs="+",
        choices=range(COUNT),
        help="write individual raw .npy volumes to output directory",
    )
    args = parser.parse_args()
    indices = args.inspect or range(COUNT)
    if args.inspect:
        args.output.mkdir(exist_ok=True, parents=True)
    else:
        atlas = np.empty((2 * SIDE, 4 * SIDE, 4 * SIDE, 4), dtype=np.uint8)
    with ProcessPoolExecutor(max_workers=args.jobs) as pool:
        for index, slab in zip(indices, pool.map(grow, indices)):
            print(index, round(float((slab[..., 0] > 64).mean()), 4), flush=True)
            if args.inspect:
                np.save(args.output / f"cloud{index:02d}.npy", slab)
            else:
                h, z, x = (index // 16) * SIDE, (index // 4 % 4) * SIDE, (index % 4) * SIDE
                atlas[h : h + SIDE, z : z + SIDE, x : x + SIDE] = slab
    if not args.inspect:
        data = atlas.tobytes()
        print("uncompressed sha256", hashlib.sha256(data).hexdigest())
        args.output.write_bytes(gzip.compress(data, compresslevel=6, mtime=0))


if __name__ == "__main__":
    main()
