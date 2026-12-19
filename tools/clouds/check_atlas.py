"""Check the stored plume atlas and the optional Java-generated mip chain."""

import argparse
import gzip
from pathlib import Path
import re

import numpy as np

from atlas import BRICK, GRID


def validate(renderer, expanded=None):
    with gzip.open(renderer / "sky/clouds/thermals.gz", "rb") as f:
        data = np.frombuffer(f.read(), np.uint8).reshape((*(BRICK * GRID), 4))
    geometry = (renderer / "programs/cloud_bounds.glsl").read_text("ascii")
    boxes = np.array([np.fromstring(row, sep=",") for row in re.findall(r"vec4\(([^)]*)\)", geometry)])
    assert boxes.shape == (32, 4)
    for i, (dx, dz, dy, base) in enumerate(boxes):
        family = i // 8
        assert 0 < base < dy and dx > 0 and dz > 0
        scale = [1.04, 1.31, 1.16, 1.11][family]
        period = 512 << family
        # No rotated footprint reaches a fourth placement cell. Also
        # check the cheaper circular pre-rejection in the voxel shader.
        radius = 0.5 * np.hypot(dx, dz) * scale / period
        assert radius + 0.365 < 1.5 and radius**2 < 1.24, (i, radius)
        height = [238, 365, 392, 330][family] + (dy - base) * scale
        assert height < [560, 1500, 2200, 3600][family]
        # Only empty padding can straddle the bottom of the world volume.
        lowest = [151, 238, 264, 232][family] - (base - 4 * dy / BRICK[0]) * scale
        assert lowest >= 96, (i, lowest)
        offset = np.array(np.unravel_index(i, tuple(GRID))) * BRICK
        cell = data[tuple(slice(a, b) for a, b in zip(offset, offset + BRICK))]
        assert np.max(cell[..., 0]) > 32
        assert np.all(cell[..., 1:3] <= cell[..., :1])
        # No support at the outer faces, even prior to mip clamping.
        for axis in range(3):
            assert not cell.take([0, -1], axis=axis).any()
    if expanded is not None:
        with expanded.open("rb") as stream:
            for level in range(4):
                assert stream.read(data.nbytes) == data.tobytes(), level
                if level == 3:
                    break
                shape = tuple(x for n in data.shape[:-1] for x in (n // 2, 2)) + (4,)
                summed = data.reshape(shape).sum(axis=(1, 3, 5), dtype=np.uint16)
                data = ((summed + 4) >> 3).astype(np.uint8)
            assert not stream.read(1), "trailing bytes"


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("renderer", type=Path)
    parser.add_argument("--expanded", type=Path, help="thermals.rgba8 written by CloudFields")
    args = parser.parse_args()
    validate(args.renderer, args.expanded)
    print("Checked 32 physical domains, channel packing and placement coverage.")
