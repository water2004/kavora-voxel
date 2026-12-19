"""Validate a baked thermal library or compare two bakes, without starting the game.

Run python tools/clouds/grow_check.py atlas.gz [other.gz] [--rebake 8 24].
The optional equality check is byte-exact and assumes matching NumPy and SciPy builds.
"""

import argparse
import gzip
import hashlib
from pathlib import Path

import numpy as np
from scipy import ndimage as nd

from grow import COUNT, SIDE, Fluid, grow


def check_fluid():
    # The pressure solve must remove divergent motion and close every wall.
    fluid = Fluid(20)
    fluid.velocity[:] = np.random.default_rng(25).standard_normal(
        fluid.velocity.shape, dtype=np.float32
    )
    fluid.project()
    divergence = np.zeros_like(fluid.water)
    for i, v in enumerate(fluid.velocity):
        if np.any(v.swapaxes(0, i)[-1]):
            raise ValueError(f"nonzero normal velocity on wall {i}")
        divergence += v - np.roll(v, 1, axis=i)
    np.testing.assert_allclose(divergence, 0, atol=8e-6)

    # Lifting and transporting completely dry air must never create water.
    fluid.advance(15, 0.15)
    np.testing.assert_array_equal(fluid.water, 0)
    np.testing.assert_array_equal(fluid.drops, 0)


def inspect_tile(index, tile):
    r, g, b, a = tile.transpose(3, 0, 1, 2)
    for i in range(3):
        ends = r.swapaxes(0, i)[[0, -1]]
        if ends.any():
            raise ValueError(f"tile {index} extends into the atlas boundary on axis {i}")

    # Independently decode the baked A channel and compare it to Euclidean
    # distances computed from the *quantized* R channel in this tile.
    support = r > 0
    if not support.any():
        raise ValueError(f"empty tile {index}")
    np.testing.assert_array_equal(a > 0, support, err_msg=f"tile {index} support")
    distance = np.clip(nd.distance_transform_edt(support) - 0.5, 0, 32)
    np.testing.assert_allclose(
        a.astype(np.float64) * (32 / 255),
        distance,
        atol=16 / 255,
        rtol=0,
        err_msg=f"tile {index} interior distance",
    )

    # A shared threshold defines a reproducible probe of the volume. It is
    # not the visibility threshold in the renderer, which also adds erosion.
    core = (r > 0.55 * 255) & (g > 0.34 * 255)
    if not core.any():
        raise ValueError(f"empty core in tile {index}")
    footprint = core.any(axis=0)
    segments = core[0] + np.count_nonzero(core[1:] & ~core[:-1], axis=0)
    crown = core[48:]
    overhang = crown.any(axis=0) & ~core[22:38].any(axis=0)
    return (
        footprint.mean(),
        core.any(axis=1).mean(),
        (segments[footprint] > 1).mean(),
        crown.sum() / core.sum(),
        overhang.sum() / max(1, crown.any(axis=0).sum()),
        b[core].mean() / 255,
    )


def check_atlas(path, rebake):
    shape = (2 * SIDE, 4 * SIDE, 4 * SIDE, 4)
    size = int(np.prod(shape))
    with gzip.open(path, "rb") as stream:
        raw = stream.read(size + 1)
    if len(raw) != size:
        raise ValueError(f"expected {size} uncompressed bytes in {path}")
    atlas = np.frombuffer(raw, np.uint8).reshape(shape)
    print(path, "raw SHA256", hashlib.sha256(raw).hexdigest())
    seen = set()
    metrics = []
    for index in range(COUNT):
        y, z, x = (index // 16) * SIDE, (index // 4 % 4) * SIDE, (index % 4) * SIDE
        tile = atlas[y : y + SIDE, z : z + SIDE, x : x + SIDE]
        digest = hashlib.sha256(tile[..., 0].tobytes()).digest()
        if digest in seen:
            raise ValueError(f"duplicate profile in tile {index}")
        seen.add(digest)
        if index in rebake:
            np.testing.assert_array_equal(tile, grow(index))
        metrics.append(inspect_tile(index, tile))
    print("family            top   side   gaps  crown  ledge  billow")
    families = ("low", "cumulus", "congestus", "anvil")
    for name, values in zip(families, np.array(metrics).reshape(4, 8, -1)):
        print(f"{name:15}", " ".join(f"{v:6.3f}" for v in values.mean(axis=0)))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("atlases", type=Path, nargs="+")
    parser.add_argument("--rebake", nargs="+", type=int, choices=range(COUNT), default=[])
    args = parser.parse_args()
    check_fluid()
    for path in args.atlases:
        check_atlas(path, args.rebake)


if __name__ == "__main__":
    main()
