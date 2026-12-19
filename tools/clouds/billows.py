"""Bake a tileable four-channel cloud erosion field. Requires NumPy and SciPy.

Axis order in memory is height, z, x, channel. Each channel is a scalar
for erosion within an independently authored volumetric envelope. RG
are two scales of compact rising cells. BA are the counterparts for wisps.
The noise design is inspired by the visual analysis and channel pairing
in A. Schneider, Nubis³ (2023), notes pp. 97-125. No samples, source code
or textures from the talk or Houdini are used to construct this field.
"""
import argparse
import hashlib
import gzip
from pathlib import Path

import numpy as np
from scipy import ndimage as nd

N = 128


def bands(rng, frequency):
    """Power-distance bubbles with soft shoulders and competition grooves."""
    side = N / frequency
    # Scatter sources without a cube lattice. The unstructured packing
    # produces both solitary bulges and tightly nested cauliflower flanks.
    count = frequency ** 3
    pos = rng.uniform(0, N, (count, 3))
    radius = side * rng.uniform(.71, 1.26, (count, 1))
    radii = radius * np.exp(rng.normal(0, .107, (count, 3)))
    strength = rng.uniform(.69, 1.06, count)
    first = np.zeros((N, N, N), np.float32)
    next_ = np.zeros_like(first)
    # Work in the small support of each seed; indices wrap before looking
    # up the two strongest cells. Ellipsoidal metrics prevent equal-sized
    # ping-pong balls. Curl advection removes remaining common axes.
    for center, r, a in zip(pos, radii, strength):
        lo = np.ceil(center-r).astype(np.int32)
        hi = np.floor(center+r).astype(np.int32)
        ij = [np.arange(l, h+1) for l, h in zip(lo, hi)]
        dy, dz, dx = [((t-u)/s)**2 for t, u, s in zip(ij, center, r)]
        region = np.ix_(*(t % N for t in ij))
        value = (a * (1 - (dy[:, None, None]+dz[None, :, None]+dx))).astype(np.float32)
        old = first[region]
        first[region] = np.maximum(value, old)
        next_[region] = np.maximum(next_[region], np.minimum(value, old))
    # Keep a connected substrate even in grooves and retain curvature in
    # the interiors. The second surface cuts into the first most where
    # both plumes have expanded strongly into one another.
    grooved = first - .87 * next_ * (.32 + .68*first)
    out = grooved * (.37 + .63*first)
    return (out - out.mean()) / out.std()


def curl(rng, sigma):
    """Periodic incompressible displacement from a smooth vector potential."""
    potential = [nd.gaussian_filter(rng.standard_normal((N, N, N), dtype=np.float32),
                                    sigma, mode="wrap") for _ in range(3)]
    def diff(i, j):
        return np.roll(potential[i], -1, j) - np.roll(potential[i], 1, j)

    v = np.stack([diff((i+2)%3, (i+1)%3)-diff((i+1)%3, (i+2)%3) for i in range(3)])
    v /= v.std()
    return v


def warp(a, p):
    return nd.map_coordinates(a, p, mode="grid-wrap", order=1, prefilter=False)


def advect(v, steps):
    # Trace particle paths backwards. Midpoint integration keeps filaments
    # continuous around eddies where a single offset would fold the domain.
    p = np.indices((N, N, N), np.float32)
    speed = v / steps
    for i in range(steps):
        at = speed if i == 0 else np.stack([warp(u, p) for u in speed])
        mid = p - .5*at
        for j in range(3):
            p[j] -= warp(speed[j], mid)
    return p


def pack(a, mean, deviation):
    """Shape the tails and preserve the chosen mean across detail types."""
    a = np.tanh(.65*(a-a.mean())/a.std())
    a = (a-a.mean()) * (deviation/a.std()) + mean
    return np.clip(np.rint(a*255), 0, 255).astype(np.uint8)


def generate(seed):
    rng = np.random.default_rng(seed)
    broad, medium, fine, tiny = [bands(rng, f) for f in (5, 11, 21, 39)]
    low = broad + .52*medium + .24*fine + .112*tiny
    high = .18*broad + .63*medium + .78*fine + .39*tiny
    a = curl(rng, 5.9)
    b = curl(rng, 2.45)
    c = curl(rng, 1.14)
    cells = advect(.87*a+.34*b+.15*c, 1)
    filaments = advect(4.8*a+1.85*b+.66*c, 4)
    # Offset the shared scales before curling. Otherwise a mixed material
    # would subtract a field from its own negative and lose edge structure.
    filaments += np.array((47, 23, 88), np.float32)[:, None, None, None]
    return np.stack([pack(warp(low, cells), .39, .159),
                     pack(warp(high, cells), .39, .144),
                     pack(-warp(low, filaments), .61, .17),
                     pack(-warp(high, filaments), .61, .152)], axis=-1)


def fit_field(seed=704311):
    rng = np.random.default_rng(seed)
    families = [bands(rng, f) for f in (4, 8, 16, 35)]
    currents = [curl(rng,f) for f in (7.0, 3.4, 1.28)]
    return (*families,*currents)


def sculpt(fields):
    mass, buds, edges, tips, a,b,c = fields
    # Broad bulges receive the least extra detail near their caps. Lobes
    # have a pronounced centre but a more agitated outer groove. Nested
    # scales remain spatially coherent as the blend varies with moisture.
    shoulder = .5 - .5*np.tanh(.87*mass)
    low = mass + (.29+.25*shoulder)*buds + (.046+.119*shoulder)*edges + .036*tips
    high = .28*mass + (.85+.17*shoulder)*buds + (.28+.21*shoulder)*edges + (.09+.10*shoulder)*tips
    cells = advect(1.41*a+.37*b+.113*c, 2)
    vapor = advect(6.5*a+2.38*b+.79*c,4)
    vapor += np.array((39,17,70),np.float32)[:,None,None,None]
    vapor_low = .71*mass+.64*buds+.36*edges+.11*tips
    vapor_high = .25*mass+.45*buds+.74*edges+.46*tips
    return np.stack([pack(warp(low,cells),.39,.159),
                     pack(warp(high,cells),.39,.144),
                     pack(-warp(vapor_low,vapor),.61,.17),
                     pack(-warp(vapor_high,vapor),.61,.152)],axis=-1)


def mip_chain(field):
    # Integer box average in the same byte layout as the renderer.
    a = field
    for n in (128, 64, 32, 16, 8, 4, 2, 1):
        assert a.shape == (n, n, n, 4)
        yield a
        if n > 1:
            b = a.reshape(n//2, 2, n//2, 2, n//2, 2, 4)
            a = ((b.sum(axis=(1, 3, 5), dtype=np.uint16)+4)//8).astype(np.uint8)


def filtered_deviation(field):
    """Exact deviation of a uniformly sampled trilinear texture.

    For a unit interval, integrate the products of two linear interpolants.
    The central covariance weight is 2/3, neighbours contribute 1/6 each.
    The 3D second moment is the tensor product of those 1D weights.
    """
    f = field.astype(np.float32) / 255
    f -= f.mean(axis=(0, 1, 2), dtype=np.float64)
    filtered = f
    for axis in range(3):
        filtered = nd.convolve1d(filtered, [1/6, 2/3, 1/6], axis, mode="wrap")
    return np.sqrt((f * filtered).mean(axis=(0, 1, 2), dtype=np.float64))


def compensated_mips(field):
    """Retain most erosion variance down to the 16 voxel mip.

    Repeated box filtering drives the local erosion threshold toward a
    constant, turning distant clouds into flat silhouettes. Correct each
    averaged level independently against its filtered spatial variance,
    tapering the gain in the final mips to avoid coarse-grid artifacts.
    """
    target = filtered_deviation(field)
    center = np.array([.39, .39, .61, .61]) * 255.
    for level, raw in enumerate(mip_chain(field)):
        if level == 0:
            yield raw
            continue
        if level == 7:
            yield np.rint(center).astype(np.uint8).reshape((1, 1, 1, 4))
            continue
        s = filtered_deviation(raw)
        strength = (1., .985, .945, .90, .68, .43, .22)[level]
        gain = np.clip(target*strength / np.maximum(s, 1e-4), 1., 2.25)
        x = raw.astype(np.float64) - raw.mean(axis=(0, 1, 2))
        result = np.clip(center + x*gain, 0., 255.)
        # Recentre after clipping to avoid a drift in mean coverage.
        result += center - result.mean(axis=(0, 1, 2))
        yield np.clip(np.rint(result), 0, 255).astype(np.uint8)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="raw mip-major rgba8 volume")
    parser.add_argument("--clustered", action="store_true", help="Use broader cells and concentrate detail on the shoulders")
    parser.add_argument("--seed", type=int, default=704311)
    parser.add_argument("--compensate", action="store_true",
                        help="partly restore trilinear variance at long distances")
    args = parser.parse_args()
    args.output.parent.mkdir(parents=True, exist_ok=True)
    levels = compensated_mips if args.compensate else mip_chain
    field = sculpt(fit_field(args.seed)) if args.clustered else generate(args.seed)
    data = b"".join(a.tobytes() for a in levels(field))
    if args.output.suffix == ".gz":
        data = gzip.compress(data, compresslevel=6, mtime=0)
    args.output.write_bytes(data)
    print(hashlib.sha256(data).hexdigest(), len(data), args.output)


if __name__ == "__main__":
    main()
