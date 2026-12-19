"""Bake a seamless four-channel 128^3 erosion field and seven box mips.

Layout is (height, z, x, RGBA) in C order. The RG pair stores coarse/fine
wispy thresholds. BA stores coarse/fine billowy thresholds. Higher values
erase more material in both pairs. Requires NumPy and SciPy.

References:
  A. Schneider, Nubis Cubed (2023), pp. 97-125 with notes, and the
  published noise authoring parameters and sampler in the Voxel Cloud Pack.
  https://www.schneidervfx.com/
  https://www.sidefx.com/docs/houdini/nodes/vop/turbnoise.html
  https://www.sidefx.com/docs/hdk/alligator_2alligator_8_c-example.html
The generator uses local PCG draws, an independent scatter algorithm and
a periodic vector potential. It needs no external assets or Houdini files.
"""

from __future__ import annotations
import argparse
import gzip
import hashlib
import math
from pathlib import Path

import numpy as np
from scipy import ndimage as nd, fft

N = 128
BLEND = 20
PAD = N + BLEND
# Empirical transfer of this impulse lattice to the measured contrast.
# Per channel the tuple holds the median, exponent and fine-scale gain.
WISP_RESPONSE = ((0.136, 1.19, 0.32), (0.1486, 1.102, 0.17))
BILLOW_RESPONSE = ((0.1174, 1.09, 0.53), (0.1163, 1.11, 0.30))


def impulse_gap(rng, frequency):
    """Scatter compact radial impulses and keep the margin of the winner.

    Each cell has one randomly weighted centre. A radius of one lattice
    spacing makes all supports with the same cell coordinates modulo three
    disjoint. This lets each class scatter by blocks without atomics.
    """
    pitch = N / frequency
    side = int(math.ceil(PAD / pitch)) + 2
    p = rng.random((side, side, side, 4), dtype="f")
    for i in range(3):
        p[..., i] += (np.arange(side, dtype="f") - 1).reshape(
            tuple(side if j == i else 1 for j in range(3))
        )
    p[..., :3] *= pitch
    p[..., :3] -= 0.5
    a = np.zeros((PAD,) * 3, dtype="f")
    b = np.zeros_like(a)
    if frequency < 8:
        for pos in p.reshape(-1, 4):
            lo = np.maximum(np.ceil(pos[:3] - pitch).astype(np.int32), 0)
            hi = np.minimum(np.ceil(pos[:3] + pitch).astype(np.int32), PAD)
            if (hi <= lo).any():
                continue
            box = tuple(slice(low, high) for low, high in zip(lo, hi))
            x, y, z = [
                ((np.arange(low, high, dtype="f") - t) / pitch) ** 2
                for low, high, t in zip(lo, hi, pos)
            ]
            r = np.sqrt(x[:, None, None] + y[None, :, None] + z)
            v = np.maximum(1.0 - r, 0.0)
            u = pos[3] * v * v * (3.0 - 2.0 * v)
            b[box] = np.maximum(b[box], np.minimum(a[box], u))
            a[box] = np.maximum(a[box], u)
        return a - b
    # Keep the block size bounded, even when pitch or padding changes.
    w = math.ceil(2 * pitch)
    box = np.arange(w, dtype=np.int32)
    stride = max(1, 524288 // (w**3))
    a, b = a.ravel(), b.ravel()
    for i, j, k in np.ndindex((3, 3, 3)):
        pts = p[i::3, j::3, k::3].reshape(-1, 4)
        for offset in range(0, len(pts), stride):
            group = pts[offset : offset + stride]
            start = np.ceil(group[:, :3] - pitch).astype(np.int32)
            xyz = start[:, :, None] + box
            xyz2 = ((xyz.astype("f") - group[:, :3, None]) / pitch) ** 2
            xyz2[(xyz < 0) | (xyz >= PAD)] = 2.0
            d2 = (
                xyz2[:, 0, :, None, None]
                + xyz2[:, 1, None, :, None]
                + xyz2[:, 2, None, None, :]
            )
            inside = d2 < 1.0
            idx = (
                (xyz[:, 0, :, None, None] * PAD + xyz[:, 1, None, :, None]) * PAD
                + xyz[:, 2, None, None, :]
            )[inside]
            v = 1.0 - np.sqrt(d2[inside])
            amp = np.broadcast_to(group[:, 3, None, None, None], d2.shape)[inside]
            u = amp * v * v * (3.0 - 2.0 * v)
            last = a[idx]
            b[idx] = np.maximum(b[idx], np.minimum(last, u))
            a[idx] = np.maximum(last, u)
    return (a - b).reshape((PAD,) * 3)


def tile(f):
    """Blend all eight translated corners over a narrow periodic overlap."""
    t = (np.arange(BLEND, dtype="f") + 0.5) / BLEND
    t = t * t * t * (t * (t * 6.0 - 15.0) + 10.0)
    for i in range(3):
        v = f.swapaxes(i, 2)
        v[..., :BLEND] = v[..., N:] + t * (v[..., :BLEND] - v[..., N:])
        f = v[..., :N].swapaxes(i, 2)
    return f.copy()


def octaves(rng, frequency, roughness, lattice_ratio, layers=5):
    """Convert authored VOP rates to our independently calibrated cell size."""
    out = np.zeros((PAD,) * 3, dtype="f")
    value = 0.0
    for k in range(layers):
        f = lattice_ratio * frequency * (2**k)
        # Do not feed unresolved sub-voxel impulses back into the texture.
        if f >= 0.50 * N:
            break
        weight = roughness**k
        out += weight * impulse_gap(rng, f)
        value += weight
    return tile(out / value)


def curl(rng, frequency):
    """Periodic 3D curl of independent scalar potentials, with three bands."""
    potential = np.zeros((3, N, N, N), dtype="f")
    for j in range(3):
        f = frequency * (2**j)
        coords = np.indices((N,) * 3, dtype="f") * (f / N)
        for i in range(3):
            knots = rng.standard_normal((f,) * 3, dtype="f")
            potential[i] += (0.5**j) * nd.map_coordinates(
                knots, coords, order=3, mode="grid-wrap"
            )

    def diff(i, j):
        return np.roll(potential[i], -1, j) - np.roll(potential[i], 1, j)

    flow = np.stack(
        [diff((i + 2) % 3, (i + 1) % 3) - diff((i + 1) % 3, (i + 2) % 3) for i in range(3)]
    )
    return flow / flow.std(dtype=np.float64).astype("f")


def phase_pair(coarse, fine, target):
    """Use a periodic translation to tune overlap across a blend pair.

    We pick a lag in the cross-correlation of the two generated bands.
    This preserves the spectrum, extrema and curvature of each band.
    """
    u = coarse.astype("f") - float(coarse.mean())
    v = fine.astype("f") - float(fine.mean())
    cross = fft.rfftn(u, workers=1) * np.conjugate(fft.rfftn(v, workers=1))
    corr = fft.irfftn(cross, workers=1) / (u.size * u.std() * v.std())
    samples = corr[::8, ::8, ::8]
    index = np.argmin(abs(samples - target))
    shift = tuple(int(8 * i) for i in np.unravel_index(index, samples.shape))
    return np.roll(fine, shift, axis=(0, 1, 2))


def calibrate(x, median, exponent, high_gain):
    """Correct our lattice and interpolation response before authoring fits.

    Our toroidal blend and discrete curl lose fine contrast. Restore a
    fraction of the one-voxel residual, then normalize by a robust median.
    These constants were calibrated against aggregate spectral and erosion
    statistics. They are local to this generator, not Houdini parameters.
    """
    detail = x - nd.gaussian_filter(x, 1.0, mode="wrap")
    raw = np.maximum(x + high_gain * detail, 0.0)
    return median * (raw / np.median(raw)) ** exponent


def wispy_erosion(x):
    """Two descending remaps cancel. Positive raw values erase more."""
    return np.clip((x + 0.1557) / 0.5924, 0.0, 1.0) ** 4


def billowy_erosion(x, y):
    """Retain large impulse centres, keeping a fine varying floor."""
    grooves = (1.0 - np.clip((x - 0.003) / 0.731, 0.0, 1.0)) ** 6
    return np.maximum(grooves, 0.214 * (1.0 - np.clip(y, 0.0, 1.0)))


def generate(seed=704311):
    rng = np.random.default_rng(seed)
    field = np.empty((N, N, N, 4), dtype="u1")
    # VOP frequency, curl frequency and advection factor. The vector
    # potential is spline interpolated. Its gradient scales with cf.
    for i, (rate, cf, offset) in enumerate(((3.9 / 1.7, 3, 0.01), (3.9, 5, 0.005))):
        raw = octaves(rng, rate, 0.608, 0.745)
        flow = curl(rng, cf)
        coords = np.indices((N,) * 3, dtype="f") + (N * cf * offset) * flow
        x = nd.map_coordinates(raw, coords, mode="grid-wrap", order=3)
        x = calibrate(x, *WISP_RESPONSE[i])
        field[..., i] = np.rint(wispy_erosion(x) * 255.0).astype("u1")
    for i, rate in enumerate((3.4, 5.0), 2):
        x = octaves(rng, rate, 0.5, 0.8)
        y = np.sqrt(octaves(rng, 26.5, 0.5, 0.8))
        x = calibrate(x, *BILLOW_RESPONSE[i - 2])
        field[..., i] = np.rint(billowy_erosion(x, 0.89 * y) * 255.0).astype("u1")
    for i, target in ((0, 0.13), (2, 0.04)):
        field[..., i + 1] = phase_pair(field[..., i], field[..., i + 1], target)
    return field


def mip_chain(field):
    for n in (128, 64, 32, 16, 8, 4, 2, 1):
        assert field.shape == (n, n, n, 4)
        yield field
        if n > 1:
            b = field.reshape(n // 2, 2, n // 2, 2, n // 2, 2, 4)
            field = ((b.sum(axis=(1, 3, 5), dtype=np.uint16) + 4) // 8).astype("u1")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="raw mip-major RGBA8 bytes, or .gz")
    parser.add_argument("--seed", type=int, default=704311)
    args = parser.parse_args()
    field = generate(args.seed)
    data = b"".join(a.tobytes() for a in mip_chain(field))
    print("raw", hashlib.sha256(data).hexdigest(), len(data))
    if args.output.suffix == ".gz":
        data = gzip.compress(data, compresslevel=6, mtime=0)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_bytes(data)
    print("file", hashlib.sha256(data).hexdigest(), len(data), args.output)


if __name__ == "__main__":
    main()
