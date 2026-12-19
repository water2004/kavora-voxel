"""Offline ice-crystal fall streaks, ice sheets and gravity-wave cloudlets.

Run python bake_cirrus.py renderer/sky/clouds/cirrus.gz
Python 3.11, numpy 2.4, scipy 1.17. No input textures or engine assets.
"""
import argparse
import gzip
import hashlib
import os
from pathlib import Path

for env in ('OPENBLAS_NUM_THREADS', 'MKL_NUM_THREADS', 'OMP_NUM_THREADS', 'NUMEXPR_NUM_THREADS'):
    os.environ[env] = '1'

import numpy as np
from scipy import fft, ndimage

N = 1024
DX = 16.0                          # metres per texel in the crystal field
SEED = 0x1C35_7AEA
F = np.float32
TAU = 2. * np.pi
KX = (TAU * fft.rfftfreq(N)).astype(F)[None, :]
KY = (TAU * fft.fftfreq(N)).astype(F)[:, None]
K2 = KX*KX + KY*KY


def clip(a):
    return np.clip(a, 0., 1.)


def centre(a):
    return (a - F(a.mean(dtype='d'))) / F(a.std(dtype='d'))


def smooth(a):
    v = clip(a)
    return v*v*(3. - 2.*v)


def diffuse(spectrum, sigma):
    return fft.irfft2(spectrum * np.exp(-.5*sigma*sigma*K2), workers=1)


def scatter(x, y, mass):
    """Periodic bilinear mass deposition, x and y measured in cell spacings."""
    x, y, mass = [np.ravel(a) for a in (x, y, mass)]
    i, j = np.floor(x).astype('i'), np.floor(y).astype('i')
    a, b = x-i, y-j
    out = np.zeros(N*N, dtype='d')
    for col, ax in ((i, 1.-a), (i+1, a)):
        for row, ay in ((j, 1.-b), (j+1, b)):
            index = (row % N)*N + col % N
            out += np.bincount(index, weights=mass * ax * ay, minlength=N*N)
    return out.astype(F).reshape(N, N)


class Jet:
    def __init__(self):
        self.rng = np.random.Generator(np.random.PCG64(SEED))

    def air(self, radius):
        spectrum = fft.rfft2(self.rng.standard_normal((N, N), dtype=F), workers=1)
        return centre(diffuse(spectrum, radius))

    def wind(self, bands):
        """Turbulent displacement from a periodic stream function, v = curl(psi)."""
        x, y = np.zeros((2, N, N), dtype=F)
        for radius, amplitude in bands:
            psi = fft.rfft2(self.rng.standard_normal((N, N), dtype=F), workers=1)
            u = diffuse(1j*KY * psi, radius)
            v = diffuse(-1j*KX * psi, radius)
            scale = amplitude / np.sqrt(.5*(u.var() + v.var()))
            x += scale*u
            y += scale*v
        return x, y

    def nucleate(self):
        """Spawn sparse ice-generating cells along separate, curved frontal segments."""
        rng = self.rng
        cells, rolls = [], []
        for _ in range(18):
            cx, cy = rng.uniform(0., N, size=2)
            heading = rng.normal(0., .49)
            side = rng.choice((-1., 1.))
            extent = rng.uniform(70., 164.)
            age = rng.uniform(980., 1630.)
            shear = rng.uniform(.0058, .012)
            arc = rng.uniform(-.65, .65)
            count = rng.integers(9, 21)
            axis = heading + rng.uniform(.40, 1.55)
            for z in np.sort(rng.uniform(-1., 1., count)):
                cross = (z*z*arc + rng.normal(0., .23)) * extent
                x = cx + extent*z*np.cos(axis) - cross*np.sin(axis)
                y = cy + extent*z*np.sin(axis) + cross*np.cos(axis)
                angle = heading + arc*z*.58 + rng.normal(0., .13)
                cells.append((x, y, angle, side, age, shear, rng.uniform(.28, 1.35)))
            rolls.append((cx, cy, axis, extent))
        return np.asarray(cells), rolls

    def fall(self, cells):
        """Integrate an ensemble in the frame of the moving cloud heads.

        For age t and terminal fall speed w, depth = wt. Differential wind
        parallel to the head is -shear*depth. A pair of exponential shear
        lengths turns the younger plume across the wind. Both terms below
        are exact time integrals. A cold pocket can support many thin trails.
        """
        rng = self.rng
        k = 30
        x, y, heading, side, age, shear, q = cells.T[:, :, None]
        shp = (len(cells), k)
        rand = lambda a, b: rng.uniform(a, b, shp)
        jitter = lambda: rng.standard_normal(shp)
        w = rand(.29, .56)
        t1 = age * rand(.66, 1.12)
        angle = heading + .026*jitter()
        dx, dy = np.cos(angle), np.sin(angle)
        # Emitting pockets elongate across the shear. Correlated trajectories
        # gather into a hook at their source and separate as the ice descends.
        width = rng.uniform(1.45, 6.6, (len(cells), 1))
        ax, ay = .74*width*jitter(), width*jitter()
        x0, y0 = x + dx*ax - dy*ay, y + dy*ax + dx*ay
        a = rand(30., 49.) / w
        b = rand(100., 154.) / w
        turn = side * (rng.uniform(1.6, 4.3, (len(cells),1)) + .32*jitter())
        curve = rng.uniform(-.49, .49, (len(cells), 1)) + .024*jitter()
        phase = rand(0., TAU)
        amp = q*rand(.65, 1.3)
        n = 208
        u = ((np.arange(n) + .5) / n)[None, :]
        def flat(v):
            return v.reshape(-1, 1).astype(F)
        life = flat(t1)
        t = life*u.astype(F)
        along = -.5 * flat(shear*w) * t*t
        lateral = flat(turn) * (flat(b)*(-np.expm1(-t/flat(b))) - flat(a)*(-np.expm1(-t/flat(a))))
        lateral += flat(curve)*along*t/life
        # Vortical crosswind at a 150-450 s correlation time.
        lateral += 10.*np.sin(t/flat(rand(50., 150.)) + flat(phase))
        xx = flat(x0) + (along*flat(dx) - lateral*flat(dy))/DX
        yy = flat(y0) + (along*flat(dy) + lateral*flat(dx))/DX
        # Depositional growth followed by sublimation and intermittent supply.
        growth = .19 + .81 * (-np.expm1(-t/147.))
        vapour = 1. + .42*np.sin(t/flat(rand(45., 139.)) + flat(phase))
        mass = flat(amp) * vapour * growth * (1.-smooth((u-.47)/.53)) * (life/n)
        young = scatter(xx, yy, mass*(1.-u))
        old = scatter(xx, yy, mass*u)
        # All broadening acts on deposited mass, before the optical response.
        e, f = fft.rfft2(young, workers=1), fft.rfft2(old, workers=1)
        line = .69*diffuse(e, .655) + 1.22*diffuse(f, .815) + .19*diffuse(e+f, 3.3)
        sheet = .27*diffuse(e+f, 3.6) + .31*diffuse(e+f, 12.) + .42*diffuse(e+f, 35.)
        return np.maximum(line, 0.), np.maximum(sheet, 0.)

    def ripples(self, rolls):
        """Nucleation near wave crests within separate finite moist patches."""
        rng = self.rng
        waves, envelope = np.zeros((2, N, N), dtype=F)
        for cx, cy, theta, extent in rolls:
            for _ in range(rng.integers(1, 4)):
                x, y = (cx, cy) + rng.normal(0., extent*.57, 2)
                angle = theta + rng.uniform(-.32, .32)
                major = extent * rng.uniform(.62, 1.34)
                minor = major * rng.uniform(.27, .68)
                size = int(np.ceil(major*1.10))
                grid = np.arange(-size, size+1)
                tx, ty = grid[None, :], grid[:, None]
                u = tx*np.cos(angle) + ty*np.sin(angle)
                v = ty*np.cos(angle) - tx*np.sin(angle)
                wet = smooth(1. - (u/major)**2 - (v/minor)**2)
                period = rng.uniform(7., 15.)
                wave = (v + rng.uniform(-.36, .36)*u*u/major) * (TAU / period)
                lift = .22 + .78*(.5+.5*np.cos(wave))**2
                index = np.ix_((int(y)+grid) % N, (int(x)+grid) % N)
                waves[index] += wet*lift
                envelope[index] += wet
        # Horizontal condensation nuclei vary in radius and spacing. At a
        # 5.5 km viewing distance a 5 texel wide granule spans about .83 deg.
        grains = np.zeros((N, N), dtype=F)
        for radius, count in ((1.18, 41000), (1.91, 23500)):
            x, y = rng.uniform(0., N, size=(2, count))
            field = scatter(x, y, rng.uniform(.23, 1., count))
            grains += diffuse(fft.rfft2(field, workers=1), radius) * (TAU*radius**2)
        return np.maximum(0., grains * waves), envelope

    def bake(self):
        cells, fronts = self.nucleate()
        line, sheet = self.fall(cells)
        ripple, banks = self.ripples(fronts)
        # A single coherent horizontal advection affects all three species.
        u, v = self.wind(((74., 14.), (26., 4.2), (8., 1.94), (2.7, .88)))
        yy, xx = np.mgrid[:N, :N].astype(F)
        def advect(a):
            return ndimage.map_coordinates(a, (yy-v, xx-u), order=1, mode='grid-wrap')
        # Finite cloud support removes the uniform translucent baseline.
        local = .45 + .126*self.air(35.) + .12*clip(sheet/8.) + .08*clip(banks)
        humid = self.air(16.)*.24 + self.air(3.2)*.086
        r = .91 * (-np.expm1(-np.maximum(0., line-.052) / 8.6))**.61 * (1.+.49*humid)
        g = .81 * (-np.expm1(-np.maximum(0., sheet*(1.+humid) - .46) / 7.25))**.78
        b = .93 * (-np.expm1(-np.maximum(0., ripple-.01) * 2.95))**.68
        # A thin tail over a translucent sheet retains filament shadows.
        # Carry the mass of each band into both channels before sampling.
        ratio = np.log1p(line) - np.log1p(diffuse(fft.rfft2(line, workers=1), 3.7))
        r *= np.clip(1. + .45*ratio, .08, 1.38)
        g *= np.clip(1. + .32*ratio, .18, 1.40)
        g = .77*g + .27*r
        shape = np.stack([advect(a) for a in (r, g, b, clip(local))], axis=-1)
        # Large-scale air masses and weak, non-divergent weather distortion.
        wet = .651 + .094*self.air(39.) + .052*self.air(9.) + .016*self.air(3.)
        family = .31 + .282*self.air(38.) + .102*self.air(13.)
        east, north = self.wind(((66., .103), (24., .032)))
        front = np.stack((wet, family, .5 + east, .5 + north), axis=-1)
        return clip(shape), clip(front)


def levels(layer):
    while True:
        yield np.rint(layer * 255.).astype(np.uint8).tobytes()
        n = layer.shape[0] // 2
        if not n:
            break
        layer = layer.reshape(n, 2, n, 2, 4).mean(axis=(1, 3))


def bake():
    return b''.join(data for layer in Jet().bake() for data in levels(layer))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    path = parser.parse_args().output
    blob = bake()
    assert len(blob) == 11184808
    print(len(blob), 'bytes, SHA256', hashlib.sha256(blob).hexdigest())
    path.parent.mkdir(exist_ok=True, parents=True)
    if path.suffix == '.gz':
        with path.open('wb') as raw, gzip.GzipFile(filename='', fileobj=raw, mode='wb',
                                                   compresslevel=4, mtime=0) as stream:
            stream.write(blob)
    else:
        path.write_bytes(blob)


if __name__ == '__main__':
    main()
