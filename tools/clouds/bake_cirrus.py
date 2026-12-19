"""Generate the two independent, periodic 2.5D ice fields consumed by cirrus.glsl.

Requires Python 3.11+, numpy, scipy. No game files, images, or network access.
The output is layer-major then largest-to-smallest mip. Each row is RGBA8 UNORM.
"""
import argparse
import gzip
import hashlib
from pathlib import Path

import numpy as np
from scipy.ndimage import map_coordinates
from scipy.spatial import cKDTree

SIDE = 1024
SEED = 0x39532E_C17C05


def limit(x):
    return np.clip(x, 0.0, 1.0)


def unit(x):
    return (x - np.float32(x.mean(dtype=np.float64))) / np.float32(x.std(dtype=np.float64))


class Periodic:
    def __init__(self):
        self.rng = np.random.Generator(np.random.PCG64(SEED))
        y, x = np.mgrid[:SIDE, :SIDE].astype('f')
        self.x, self.y = (x + .5) / SIDE, (y + .5) / SIDE

    def noise(self, nx, ny, uv=None):
        x, y = (self.x, self.y) if uv is None else uv
        knots = self.rng.standard_normal((ny, nx), dtype='f')
        return unit(map_coordinates(knots, (y * ny, x * nx), order=3, mode="grid-wrap"))

    def bands(self, octaves, uv=None):
        return unit(sum(weight * self.noise(nx, ny, uv) for nx, ny, weight in octaves))

    def clusters(self, count, uv):
        # Periodic distance to the nearest drop, with random radii and strengths.
        seeds = self.rng.random((count, 2))
        xy = np.stack(uv, -1).astype('d') % 1.0
        distance, idx = cKDTree(seeds, boxsize=1.).query(xy, workers=1)
        radius = self.rng.uniform(.40, .78, count) / np.sqrt(count)
        strength = self.rng.uniform(.55, 1., count)
        return (strength[idx] * limit(1. - (distance / radius[idx]) ** 2) ** .66).astype('f')

    def fallstreaks(self, uv):
        # Punch out tiny heads with longer curved fall trails. The individual
        # footprints wrap at both tile edges before the common flow distortion.
        field = np.zeros((SIDE, SIDE), dtype='f')
        for _ in range(133):
            cx, cy = self.rng.integers(SIDE, size=2)
            span = self.rng.integers(69, 210)
            angle, curve, width = self.rng.uniform([-.52, -.48, .042], [.52, .48, .115])
            zone = np.arange(-span, span+1)
            x = zone[None, :].astype('f') / span
            y = zone[:, None].astype('f') / span
            t = np.float32(np.cos(angle))*x + np.float32(np.sin(angle))*y
            z = np.float32(np.cos(angle))*y - np.float32(np.sin(angle))*x
            bend = np.float32(curve) * (t * t - .4*t)
            centre = (z - bend) / np.float32(width)
            trail = limit(1. - abs(t)) * limit(1. + 6.*t) * np.exp(-centre**2)
            head = np.exp(-42.*t*t - .32*centre*centre)
            field[np.ix_((zone+cy) % SIDE, (zone+cx) % SIDE)] += .6*head + trail
        xy = (uv[1]*SIDE - .5, uv[0]*SIDE - .5)
        return map_coordinates(field, xy, order=1, mode="grid-wrap")

    def cloudlets(self):
        n = self.noise
        # Follow broad streamlines, then bend fine fibres into their fall streaks.
        u = self.x + .017*n(4, 5) + .004*n(10, 11) + .00095*n(28, 32) + .00035*n(74, 86)
        v = self.y + .019*n(3, 4) + .0041*n(9, 11) + .0011*n(27, 32) + .00031*n(85, 94)
        uv = (u, v)
        flow = self.bands([(4, 8, .78), (10, 21, .42), (22, 48, .19)], uv)
        fibres = self.bands([(5, 27, .52), (9, 77, .44), (18, 167, .37),
                             (38, 318, .30), (88, 450, .19)], uv)
        loose = (self.x + .42*(u - self.x), self.y + .46*(v - self.y))
        heads = self.fallstreaks(loose)

        # A nearly continuous ice sheet, ragged where the moist air runs out.
        veil = self.bands([(6, 7, .70), (13, 17, .49), (31, 35, .35), (71, 84, .23),
                           (138, 164, .16), (290, 341, .12)], uv)
        grain = self.bands([(75, 86, .58), (147, 180, .43), (328, 358, .34)], uv)
        strand = .22 + .113*flow + .132*fibres + .09*veil + .048*grain
        streak = limit(strand + heads * (.42 + .125*grain + .145*fibres)) ** 1.22
        wispy = limit(.40 + .19*veil + .050*grain + .045*fibres) ** 1.14

        # Multiple radii break up Voronoi facets into rows of scalloped puffs.
        puffs = .33*self.clusters(2560, loose) + .23*self.clusters(7700, loose)
        ridges = self.bands([(6, 17, .72), (17, 35, .52), (63, 86, .33)], uv)
        rounded = limit(puffs + .076*ridges + .129*veil + .085*grain + .207)
        local = limit(.50 + .21*n(4, 5, uv) + .09*n(10, 10, uv))
        return np.stack([streak, wispy, rounded, local], axis=-1)

    def climate(self):
        # Separate broad, moving fields for ice supply, family, and a wind warp.
        synoptic = [(4, 5, .74), (8, 11, .52), (16, 23, .33), (38, 49, .18),
                    (71, 88, .105), (155, 166, .063)]
        humidity = limit(.57 + .175*self.bands(synoptic))
        family = limit(.34 + .32*self.bands([(4, 5, .72), (8, 14, .47), (16, 22, .21)]))
        warp = [(3, 4, .72), (6, 7, .41), (15, 17, .105)]
        dx = limit(.50 + .19*self.bands(warp))
        dy = limit(.50 + .19*self.bands(warp))
        return np.stack([humidity, family, dx, dy], axis=-1)


def mip_chain(layer):
    # Filter in linear space before quantizing, including the weather channels.
    while True:
        yield np.rint(layer * 255.).astype(np.uint8).tobytes()
        size = layer.shape[0]
        if size == 1:
            return
        layer = layer.reshape(size//2, 2, size//2, 2, 4).mean(axis=(1, 3))


def bake():
    fields = Periodic()
    return b''.join(data for generator in (fields.cloudlets, fields.climate)
                    for data in mip_chain(generator()))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="cirrus.rgba8 or cirrus.rgba8.gz")
    dst = parser.parse_args().output
    blob = bake()
    print("RGBA8", len(blob), "bytes, SHA256", hashlib.sha256(blob).hexdigest())
    dst.parent.mkdir(parents=True, exist_ok=True)
    if dst.suffix == ".gz":
        with dst.open("wb") as stream:
            with gzip.GzipFile(filename="", mode="wb", fileobj=stream, mtime=0,
                               compresslevel=3) as compressed:
                compressed.write(blob)
    else:
        dst.write_bytes(blob)


if __name__ == "__main__":
    main()
