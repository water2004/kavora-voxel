"""Offline seed heads, crystal fallstreaks, convective cells and fine strands.

Run python bake_cirrus.py renderer/sky/clouds/cirrus.gz
Python 3.11, numpy 2.4, scipy 1.17. No input textures or engine assets.
"""

import argparse
import gzip
import hashlib
import os
from pathlib import Path

os.environ["OPENBLAS_NUM_THREADS"] = "1"
os.environ["OMP_NUM_THREADS"] = "1"
os.environ["MKL_NUM_THREADS"] = "1"
os.environ["NUMEXPR_NUM_THREADS"] = "1"

import numpy as np
from scipy import fft, ndimage

N = 1024
DX = 16.0  # metres per texel in the crystal field
SEED = 0x1C35_7AEA
F = np.float32
TAU = 2.0 * np.pi
KX = (TAU * fft.rfftfreq(N)).astype(F)[None, :]
KY = (TAU * fft.fftfreq(N)).astype(F)[:, None]
K2 = KX * KX + KY * KY


def clip(a):
    return np.clip(a, 0.0, 1.0)


def centre(a):
    return (a - F(a.mean(dtype="d"))) / F(a.std(dtype="d"))


def smooth(a):
    v = clip(a)
    return v * v * (3.0 - 2.0 * v)


def diffuse(spectrum, sigma):
    return fft.irfft2(spectrum * np.exp(-0.5 * sigma * sigma * K2), workers=1)


def scatter(x, y, mass):
    """Periodic bilinear mass deposition, x and y measured in cell spacings."""
    x, y, mass = [np.ravel(a) for a in (x, y, mass)]
    i, j = np.floor(x).astype("i"), np.floor(y).astype("i")
    a, b = x - i, y - j
    out = np.zeros(N * N, dtype="d")
    for col, ax in ((i, 1.0 - a), (i + 1, a)):
        for row, ay in ((j, 1.0 - b), (j + 1, b)):
            index = (row % N) * N + col % N
            out += np.bincount(index, weights=mass * ax * ay, minlength=N * N)
    return out.astype(F).reshape(N, N)


class Jet:
    def __init__(self, seed=SEED):
        self.rng = np.random.Generator(np.random.PCG64(seed))

    def air(self, radius):
        spectrum = fft.rfft2(self.rng.standard_normal((N, N), dtype=F), workers=1)
        return centre(diffuse(spectrum, radius))

    def wind(self, bands):
        """Turbulent displacement from a periodic stream function, v = curl(psi)."""
        x, y = np.zeros((2, N, N), dtype=F)
        for radius, amplitude in bands:
            psi = fft.rfft2(self.rng.standard_normal((N, N), dtype=F), workers=1)
            u = diffuse(1j * KY * psi, radius)
            v = diffuse(-1j * KX * psi, radius)
            scale = amplitude / np.sqrt(0.5 * (u.var() + v.var()))
            x += scale * u
            y += scale * v
        return x, y

    def nucleate(self):
        """Spawn sparse ice-generating cells along separate, curved frontal segments."""
        rng = self.rng
        cells, rolls = [], []
        for _ in range(18):
            cx, cy = rng.uniform(0.0, N, size=2)
            heading = rng.normal(0.0, 0.49)
            side = rng.choice((-1.0, 1.0))
            extent = rng.uniform(70.0, 164.0)
            age = rng.uniform(980.0, 1630.0)
            shear = rng.uniform(0.0058, 0.012)
            arc = rng.uniform(-0.65, 0.65)
            count = rng.integers(9, 21)
            axis = heading + rng.uniform(0.40, 1.55)
            for z in np.sort(rng.uniform(-1.0, 1.0, count)):
                cross = (z * z * arc + rng.normal(0.0, 0.23)) * extent
                x = cx + extent * z * np.cos(axis) - cross * np.sin(axis)
                y = cy + extent * z * np.sin(axis) + cross * np.cos(axis)
                # Front normals decide where new crystals form. Their
                # trajectories share the local wind even where fronts cross.
                angle = 0.35 * heading + arc * z * 0.132 + rng.normal(0.0, 0.070)
                cells.append((x, y, angle, side, age, shear, rng.uniform(0.28, 1.35)))
            rolls.append((cx, cy, axis, extent))
        return np.asarray(cells), rolls

    def fall(self, cells):
        """Deposit upper seed heads and lower precipitation as separate masses.

        All lengths are metres unless the variable is a texture coordinate.
        With settling speed w and vertical shear S the along-jet drift in
        the cloud-head frame is -S*w*t*t/2. The transverse component decays
        with depth. Young crystals turn across the flow then into a tail.
        """
        rng = np.random.Generator(np.random.PCG64(SEED + 49))
        strands = 24
        samples = 288
        n = len(cells) * strands

        def rep(a):
            return np.repeat(a, strands).reshape(-1, 1).astype(F)

        def seed(lo, hi):
            return rep(rng.uniform(lo, hi, len(cells)))

        def randoms():
            return rng.standard_normal((n, 1), dtype=F)

        xx, yy, heading, side, lifetime, shear, supply = map(rep, cells.T)
        direction = heading + 0.055 * randoms()
        dx, dy = np.cos(direction), np.sin(direction)
        # Nucleation pockets distributed along the feeder. A narrow group
        # of streamlines shares one hook. Wider ones become fibratus.
        band = seed(1.25, 6.85)
        cx = 2.65 * band * randoms()
        cy = 1.21 * band * randoms()
        x0 = xx + cx * dx - cy * dy
        y0 = yy + cx * dy + cy * dx
        w = np.clip(seed(0.24, 0.39) + 0.038 * randoms(), 0.16, 0.53)
        time = np.clip(lifetime * (0.91 + 0.105 * randoms()), 670.0, 1880.0)
        grid = (np.arange(samples, dtype=F)[None, :] + 0.5) / samples
        u = grid**0.625
        jac = 0.625 * grid ** (-0.375)
        t = time * u
        depth = w * t
        # Accelerating fall in shear and a short transverse entrainment
        # phase at the head. Avoid a common turn radius or regular carrier.
        spread = seed(0.09, 0.43)
        fraction = smooth((seed(0.0, 1.0) - 0.42) / 0.42)
        speed = side * (spread + fraction * seed(0.24, 1.15)) * (1.0 + 0.13 * randoms())
        scale = seed(42.0, 82.0) / w
        along = -0.5 * shear * w * t * t
        across = (
            speed * scale * (-np.expm1(-t / scale))
            + along * (seed(-0.046, 0.046) + 0.012 * randoms()) * u
        )
        x = x0 + (dx * along - dy * across) / DX
        y = y0 + (dy * along + dx * across) / DX

        # Shared small-scale changes of saturation along the feeder, plus
        # brief fluctuations of individual crystals. These create irregular
        # gaps in long trails that otherwise collapse into parallel wires.
        def knots(count, shared):
            nr = len(cells) if shared else n
            values = rng.standard_normal((nr, count + 1), dtype=F)
            z = u * count
            i = np.floor(z).astype("i")
            f = smooth(z - i.astype(F))
            p = np.arange(n)[:, None] // (strands if shared else 1)
            return values[p, i] + f * (values[p, i + 1] - values[p, i])

        vapour = np.clip(0.90 + 0.56 * knots(10, True) + 0.36 * knots(31, False), 0.01, 2.2)
        birth = seed(-30.0, 120.0) + randoms() * 43.0
        growth = 0.32 + 0.68 * (-np.expm1(-t / 101.0))
        mass = supply * growth * vapour * smooth((t - birth) / seed(96.0, 190.0))
        mass *= 1.0 - smooth((u - 0.54) / 0.46)
        mass *= np.maximum(0.17, 0.98 + 0.18 * randoms()) * time * jac / samples
        # Deposit in overlapping age ranges to preserve the source and
        # its tail at different heights. Upper and lower share trajectories.
        transition = smooth((depth - seed(38.0, 102.0)) / seed(96.0, 151.0))
        upper = scatter(x, y, mass * (1.0 - transition))
        lower = scatter(x, y, mass * transition)
        return upper, lower

    def cells(self, fronts):
        """Pattern-forming convection in finite banks of saturated air.

        Use a semi-implicit Swift-Hohenberg step. The positive quadratic
        term breaks up/down symmetry. Moisture selects unstable regions
        in a curved front. Newly formed narrow cells and a coarsening
        population occupy adjacent areas of the bank.
        """
        flow = Jet(SEED + 69)
        rng = flow.rng
        envelope = np.zeros((N, N), dtype=F)
        for cx, cy, ang, extent in fronts:
            for _ in range(rng.integers(1, 4)):
                major = extent * rng.uniform(0.75, 1.66)
                minor = major * rng.uniform(0.33, 0.71)
                x, y = (cx, cy) + rng.normal(0.0, extent * 0.52, 2)
                theta = 0.42 * ang + rng.uniform(-0.34, 0.34)
                side = int(np.ceil(major * 1.25))
                p = np.arange(-side, side + 1, dtype=F)
                u = p[None, :] * np.cos(theta) + p[:, None] * np.sin(theta)
                v = p[:, None] * np.cos(theta) - p[None, :] * np.sin(theta)
                v += rng.uniform(-0.35, 0.35) * u * u / major
                area = smooth(1.0 - (u / major) ** 2 - (v / minor) ** 2)
                at = np.ix_((int(y) + p.astype("i")) % N, (int(x) + p.astype("i")) % N)
                envelope[at] = np.maximum(envelope[at], area)
        support = clip(1.4 * envelope + 0.23 * flow.air(27.0) + 0.13 * flow.air(6.0))

        # Eddies with two characteristic scales. Semi-implicit integration
        # leaves initially preferred wavelengths, not individual fixed cells.
        def pattern(wavelength):
            k0 = TAU / wavelength
            d = F(0.36)
            rate = 0.074 + 0.22 * support + 0.055 * flow.air(24.0)
            scale = (1.0 / (1.0 + d * (1.0 - K2 / (k0 * k0)) ** 2)).astype(F)
            state = 0.22 * flow.rng.standard_normal((N, N), dtype=F)
            for _ in range(16):
                drift = state * (rate + state * (1.03 - state))
                rhs = state + d * (drift - F(drift.mean(dtype="d")))
                state = fft.irfft2(fft.rfft2(rhs, workers=1) * scale, workers=1)
            return centre(state)

        small = pattern(6.4)
        coarse = pattern(14.2)
        weight = smooth(0.49 + 0.27 * flow.air(45.0) + 0.086 * flow.air(11.0))
        shift_x, shift_y = flow.wind(((25.0, 2.7), (8.0, 1.14), (2.1, 0.28)))
        yy, xx = np.mgrid[:N, :N].astype(F)
        w = coarse * weight + small * (1.0 - weight)
        w = ndimage.map_coordinates(w, (yy + shift_y, xx + shift_x), order=1, mode="grid-wrap")
        supersaturation = (
            0.31 + 0.31 * w + 0.22 * flow.air(2.5) + 0.18 * flow.air(9.2) + 0.092 * flow.air(1.1)
        )
        tufts = smooth((supersaturation + 0.35) / 1.46)
        bank = smooth((support - 0.085) / 0.68)
        shelf = clip(
            0.68 * bank
            + 0.26 * smooth((envelope - 0.01) / 0.38)
            + 0.12 * clip(flow.air(25.0) - 0.42)
        )
        local = np.maximum(0.0, supersaturation + 0.15)
        return shelf * (0.074 + 0.65 * tufts + 0.272 * (1.0 - np.exp(-local * 1.3)))

    def departure(self):
        """Backtrace the periodic displacement by scaling and squaring.

        For this 16 m grid keep the broad winds, then roll off the strain of
        smaller eddies. Ice already curls with height in fall(). A declining
        displacement/radius ratio lets adjacent filaments bend together.
        """
        u, v = self.wind(((88.0, 11.4), (29.0, 3.23), (8.0, 0.73), (2.7, 0.133)))
        yy, xx = np.mgrid[:N, :N].astype(F)
        # Compose sixteen short steps on the torus. Interpolate offsets
        # rather than absolute coordinates to avoid a jump at the wrap.
        u *= -1.0 / 16.0
        v *= -1.0 / 16.0
        for _ in range(4):
            at = (yy + v, xx + u)
            u += ndimage.map_coordinates(u, at, order=1, mode="grid-wrap")
            v += ndimage.map_coordinates(v, at, order=1, mode="grid-wrap")
        return yy + v, xx + u

    def fine(self):
        """Independent continuous filament supply in the advected frame.

        Emit short bundles along the local jet. Their young and old ends
        disperse differently. Integrate in a single signed channel so the
        runtime can retain subpixel variations without stamping banks.
        """
        flow = Jet(SEED + 3)
        rng = flow.rng
        bundles = 14300
        size = (bundles, 1)
        x, y = rng.uniform(0.0, N, (2, bundles, 1)).astype(F)
        theta = rng.normal(0.0, 0.24, size).astype(F)
        side = rng.normal(0.0, 0.075, size).astype(F)
        speed = rng.uniform(7.0, 56.0, size).astype(F)
        width = rng.uniform(0.35, 2.5, size).astype(F)
        scale = rng.uniform(0.38, 1.32, size).astype(F)
        u = (np.arange(56, dtype=F)[None, :] + 0.5) / 56.0
        mass = np.zeros((N, N), dtype=F)
        for _ in range(3):
            deviation = rng.standard_normal(size, dtype=F) * width
            lift = (0.14 * rng.standard_normal(size, dtype=F) + 0.52) * u
            along = speed * u
            cross = side * along * (1.0 - u) + deviation * (0.3 + lift)
            px = x + along * np.cos(theta) - cross * np.sin(theta)
            py = y + along * np.sin(theta) + cross * np.cos(theta)
            deposit = scale * np.sqrt(np.maximum(0.0, u * (1.0 - u))) * (0.45 + 0.55 * lift)
            mass += scatter(px, py, deposit)
        jet = fft.rfft2(mass, workers=1)
        high = centre(diffuse(jet, 0.69) - diffuse(jet, 2.42))
        small = 0.79 * centre(diffuse(jet, 1.85) - diffuse(jet, 6.3)) + 0.71 * high
        # Weak isotropic condensation inside the strong advective field.
        small += 0.67 * flow.air(0.92) + 0.31 * flow.air(2.28)
        x, y = flow.wind(((36.0, 5.1), (11.0, 1.08), (3.5, 0.33)))
        iy, ix = np.mgrid[:N, :N].astype(F)
        signal = ndimage.map_coordinates(small, (iy + y, ix + x), order=1, mode="grid-wrap")
        signal = np.tanh(0.49 * centre(signal))
        return clip(0.5 + 0.46 * (signal - F(signal.mean(dtype="d"))))

    def bake(self):
        cells, fronts = self.nucleate()
        head, tail = self.fall(cells)
        cumulus = self.cells(fronts)
        source = self.departure()

        def move(a):
            return ndimage.map_coordinates(a, source, order=1, mode="grid-wrap")

        def mass_response(m, core_scale, halo_scale):
            raw = fft.rfft2(m, workers=1)
            core = diffuse(raw, core_scale)
            loose = diffuse(raw, halo_scale)
            cloud = diffuse(raw, 18.0)
            # Two widths carry the optically bright body and its skirt.
            # Preserve low-amplitude filaments between feeder cells.
            supply = Jet(SEED + 290 + int(core_scale * 100))
            vapour = np.maximum(
                0.04,
                1.0 + 0.22 * supply.air(4.5) + 0.16 * supply.air(1.25) + 0.18 * supply.air(24.0),
            )
            precise = np.maximum(0.0, core - 0.015) * vapour
            fringe = np.maximum(0.0, loose - 0.16)
            veil = np.maximum(0.0, cloud - 0.36)
            a = (precise / (precise + 4.64)) ** 0.80
            b = (fringe / (fringe + 3.48)) ** 0.86
            c = veil / (veil + 3.8)
            ridge = np.log1p(precise) - np.log1p(np.maximum(loose, 0.0))
            return 0.65 * a * np.clip(1.0 + 0.58 * ridge, 0.16, 1.32) + 0.24 * b + 0.20 * c

        upper = mass_response(head, 0.80, 3.3)
        lower = mass_response(tail, 0.69, 2.6)
        # Reserve each channel for a physical population. Upper hooks
        # and precipitating tails retain independent parallax at runtime.
        shape = np.stack((move(upper), move(lower), move(cumulus), self.fine()), axis=-1)
        # Give all three populations the same independent synoptic field.
        state = Jet(SEED + 1047)
        wet = 0.651 + 0.094 * state.air(39.0) + 0.052 * state.air(9.0) + 0.016 * state.air(3.0)
        family = 0.31 + 0.282 * state.air(38.0) + 0.102 * state.air(13.0)
        east, north = state.wind(((79.0, 0.087), (32.0, 0.018)))
        front = np.stack((wet, family, 0.5 + east, 0.5 + north), axis=-1)
        return clip(shape), clip(front)


def levels(layer):
    while True:
        yield np.rint(layer * 255.0).astype(np.uint8).tobytes()
        n = layer.shape[0] // 2
        if not n:
            break
        layer = layer.reshape(n, 2, n, 2, 4).mean(axis=(1, 3))


def bake():
    return b"".join(data for layer in Jet().bake() for data in levels(layer))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    path = parser.parse_args().output
    blob = bake()
    assert len(blob) == 11184808
    print(len(blob), "bytes, SHA256", hashlib.sha256(blob).hexdigest())
    path.parent.mkdir(exist_ok=True, parents=True)
    if path.suffix == ".gz":
        with (
            path.open("wb") as raw,
            gzip.GzipFile(filename="", fileobj=raw, mode="wb", compresslevel=4, mtime=0) as stream,
        ):
            stream.write(blob)
    else:
        path.write_bytes(blob)


if __name__ == "__main__":
    main()
