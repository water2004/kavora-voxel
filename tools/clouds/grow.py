"""Bake an original library of moist convection snapshots. No game or GPU required.

Array axes are height, world Z, world X. Units in the solver are voxel widths
and time steps, NOT SI meteorology. The shader chooses the physical dimensions.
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


class Fluid:
    """Semi-Lagrangian transport, buoyancy and a Neumann pressure projection."""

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
        # Store the positive face of each cell. The back difference is
        # adjoint to the forward pressure gradient including at the walls.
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
        # Stable air above the inversion arrests the updraft and drives
        # lateral outflow. Dry entrained air evaporates suspended droplets.
        lid = ramp(cap - 6, cap + 3, y)
        saturation = .22 + .17 * np.exp(-y / 11) + .48 * lid
        equilibrium = np.maximum(0, self.water - saturation)
        change = .48 * (equilibrium - self.drops)
        self.drops += change
        self.heat += change * .34
        v[0] += (.115 * self.heat + .036 * self.water - .055 * self.drops) * (1 - lid)
        v[0] -= lid * (.44 * np.maximum(v[0], 0) + .08 * self.water)
        v[2] += wind * (.003 * y + lid * .34) * self.water
        self.project()
        centered = np.stack([.5 * (a + np.roll(a, 1, axis=i)) for i, a in enumerate(v)])
        depart = self.cell - centered

        def move(a):
            return nd.map_coordinates(a, depart, order=1, mode="nearest", prefilter=False)

        for a in v:
            a[:] = move(a) * .986
        self.heat = move(self.heat) * .974
        self.water = move(self.water) * .993
        self.drops = np.minimum(move(self.drops), self.water)


def grow(index):
    rng = np.random.default_rng(81283 + 127 * index)
    family = index // 8  # broken decks, fair cumulus, congestus, anvil
    n = SIDE
    f = Fluid(n)
    y, z, x = f.cell
    gust = noise(rng, 8, n)
    perturb = .8 * gust + .32 * noise(rng, 19, n)
    cap = (25, 47, 61, 50)[family] + rng.uniform(-2, 2)
    wind = rng.uniform(.06, .17) if family == 3 else rng.uniform(-.07, .09)
    duration = (24, 24, 31, 52)[family] + index % 5
    # Multiple nearby, intermittently fed thermals make connected masses
    # as well as clear passages. Smaller updrafts start later on the flanks.
    count = (13, 10, 10, 12)[family] + index % 3
    sources = []
    cx = 26 if family == 3 else 32
    for j in range(count):
        angle = j * 2.39996 + rng.uniform(-.65, .65)
        r = (21, 19, 17, 17)[family] * np.sqrt(j / count)
        u, v = cx + r * np.cos(angle), 32 + r * np.sin(angle)
        width = rng.uniform(3.1, 5.6) if j else (5, 5, 5, 6)[family]
        bed = rng.uniform(6, 9)
        d = ((x[:16] - u)**2 + (z[:16] - v)**2) / width**2 + ((y[:16] - bed) / 3.8)**2
        source = ramp(1.8, .02, d - .38 * perturb[:16])
        delay = rng.integers(2, int(duration * .67)) if j else 0
        sources.append((source, delay, rng.uniform(0, 6), rng.uniform(.60, 1.12) if j else 1.12))
    for i, a in enumerate(f.velocity):
        a[:] = noise(rng, 12, n) * .29
    for t in range(duration):
        for src, start, phase, power in sources:
            if t < start:
                continue
            pulse = .69 + .31 * np.cos(phase + t * .37)
            emission = src * (pulse * power)
            f.water[:16] = np.maximum(f.water[:16], emission * 1.65)
            f.heat[:16] = np.maximum(f.heat[:16], emission * 1.32)
            a = f.velocity[0, :16]
            a += emission * (.83 - .45 * a)
        f.advance(cap, wind)

    # Suppress boundary material, not detached clouds. Refit the active
    # volume with a clear apron so atlas filtering never reaches a neighbour.
    liquid = f.drops * ramp(5, 11, y + perturb) * ramp(n-1, n-6, y)
    for a in (x, z):
        liquid *= ramp(1, 7, a) * ramp(n-2, n-8, a)
    liquid *= np.clip(1 + .19 * perturb, .43, 1.56)
    # Shear above the freezing level carries the outflow downwind.
    # A horizontal displacement avoids tilting the cloud base.
    coords = f.cell.copy()
    coords[0] += perturb
    coords[1] += 1.55 * noise(rng, 9, n)
    coords[2] += 1.6 * noise(rng, 8, n)
    if family == 3:
        coords[2] -= ramp(24, 50, y) * (y-24)*.23
    liquid = nd.map_coordinates(liquid, coords, order=1)
    f.velocity[0] = nd.map_coordinates(f.velocity[0], coords, order=1)
    bounds = nd.find_objects((liquid > .042).astype(np.uint8))
    if not bounds:
        raise ValueError(f"empty thermal {index}")
    box = bounds[0]
    lo = np.array([s.start for s in box])
    width = np.array([s.stop for s in box]) - lo
    width[1:] = np.maximum(width[1:], .72 * max(width[1:]))
    coords = np.array([(a - (n-1)*.5) * w/(n-9) + (s.start+s.stop-1)*.5
                       for a, s, w in zip(f.cell, box, width)], dtype=np.float32)
    q = nd.map_coordinates(liquid, coords, order=1)
    lift = nd.map_coordinates(f.velocity[0], coords, order=1)
    mask = q > .042
    inside = nd.distance_transform_edt(mask)
    outside = nd.distance_transform_edt(~mask)
    profile = ramp(-1.9, 6.1, inside - outside + np.clip(q * 2.2, 0, 1.8))
    density = ramp(0, .68, nd.gaussian_filter(q, 1.1))
    kind = ramp(-.4, 1.4, lift * .6 + density * .65 + .55 * ramp(4, 23, y))
    # Exterior clearance in source texels, rounded down and shortened by
    # the trilinear support radius. Never used to enlarge the silhouette.
    clearance = np.clip((outside - 3.5) / 48, 0, 1)
    atlas = np.stack([profile, density, kind * (profile > 0), clearance], axis=-1)
    return (atlas * 255).astype(np.uint8)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--jobs", type=int, default=2)
    parser.add_argument("--inspect", type=int, nargs="+", help="write individual raw .npy volumes to output directory")
    args = parser.parse_args()
    indices = args.inspect or range(COUNT)
    if args.inspect:
        args.output.mkdir(exist_ok=True, parents=True)
    else:
        atlas = np.empty((2*SIDE, 4*SIDE, 4*SIDE, 4), dtype=np.uint8)
    with ProcessPoolExecutor(max_workers=args.jobs) as pool:
        for index, slab in zip(indices, pool.map(grow, indices)):
            print(index, round(float((slab[..., 0] > 64).mean()), 4), flush=True)
            if args.inspect:
                np.save(args.output / f"cloud{index:02d}.npy", slab)
            else:
                h, z, x = (index // 16)*SIDE, (index // 4 % 4)*SIDE, (index % 4)*SIDE
                atlas[h:h+SIDE, z:z+SIDE, x:x+SIDE] = slab
    if not args.inspect:
        data = atlas.tobytes()
        print("uncompressed sha256", hashlib.sha256(data).hexdigest())
        args.output.write_bytes(gzip.compress(data, compresslevel=6, mtime=0))


if __name__ == "__main__":
    main()
