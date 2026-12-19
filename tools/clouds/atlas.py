"""Bake isotropic convective plumes to a premultiplied, filtered 3D atlas.

Input is the unscaled output of convection/convection.py. Source and storage
arrays use Y,Z,X axis order, while GLSL addresses them at (X,Z,Y).
The stretching below is a storage transform only. Always bind the corresponding
cloud_bounds.glsl so the renderer can reconstruct physical coordinates.
"""

from __future__ import annotations

import argparse
import gzip
import hashlib
import io
from pathlib import Path

import numpy as np
from scipy import ndimage as nd

BRICK = np.array([96, 64, 96])
GRID = np.array([2, 4, 4])
BORDER = 6  # keep neighbouring stamps out of mip 3 trilinear footprints


def ramp(value, lo, hi):
    t = np.clip((value - lo) / (hi - lo), 0, 1)
    return t * t * (3 - 2 * t)


def properties(q, lift, spacing, base):
    """Encode P, PW, PK and distance in the original isotropic CFD grid.

    P follows distance to the wet interface. W measures local condensed
    water relative to the surrounding air. K favours updrafts reaching
    outward-facing shoulders. The transfer functions are our calibration.
    """
    wet = q > 0.12
    signed = nd.distance_transform_edt(wet) - nd.distance_transform_edt(~wet)
    signed = np.float32(signed - 0.5 * np.sign(signed))
    signed = nd.gaussian_filter(signed, 0.38)
    signed += np.clip((q - 0.12) * 2, -0.3, 0.5)
    # This profile measures a few local cells in every family. A physical
    # metre cap is only applied below for the wide in-scattering volume.
    core = ramp(signed, -1.5, 3.55) ** 1.7
    # Preserve the original support of dilute, exterior cells. The
    # inward distance is already nonzero for every q above 0.012.
    scale = np.clip(spacing / 14, 0.4, 1.6)
    fringe = ramp(spacing * signed, -28 * scale, 106 * scale)
    fringe *= 0.5 + 0.5 * np.sqrt(np.clip((q - 0.01) / 0.98, 0, 1))
    blend = ramp(q, 0.012, 0.045)
    profile = (fringe + blend * (core - fringe)) * ramp(q, 0.002, 0.066)

    # Separate the concentration in a parcel from the thickness of its
    # host plume. The regularizer avoids amplifying nearly dry wisps.
    mean = nd.gaussian_filter(q, 2.0)
    concentration = q / (q + mean + 0.03)
    water = 0.14 + 0.345 * ramp(concentration, 0.235, 0.72)

    # The solver stores velocity on positive Y faces. Average both faces
    # of a cell. The top normal of a rising lobe faces decreasing liquid.
    vy = 0.5 * (lift + np.roll(lift, 1, axis=0))
    gy, gz, gx = np.gradient(nd.gaussian_filter(q, 1.35))
    normal_y = -gy / np.sqrt(gx * gx + gy * gy + gz * gz + 0.005**2)
    advance = np.maximum(vy, 0) * (0.72 + 0.56 * normal_y)
    y = np.arange(len(q), dtype=np.float32)[:, None, None]
    kind = ramp(advance, 0.78, 1.95) * ramp(y - base, 1.0, 8.0)

    inward = nd.distance_transform_edt(q > 0.012).astype(np.float32)
    depth = np.clip((inward - 0.5) * (spacing / 128), 0, 1)
    return tuple(np.float32(x) for x in (profile, profile * water, profile * kind, depth))


def encode(path):
    with np.load(path, allow_pickle=False) as source:
        q = source["liquid"]
        lift = source["velocity_y"]
        base = int(source["bounds_yzx"][0, 0])
        spacing = float(source["voxel_size_m"])
        if (q.shape != (128,) * 3 or lift.shape != q.shape or not np.isfinite(spacing)
                or spacing <= 0 or not np.isfinite(q).all() or not np.isfinite(lift).all()):
            raise ValueError(f"invalid source {path}")
        channels = properties(q, lift, spacing, base)
    # Select the complete nonzero volume, not just the denser bounding
    # box used to establish the physical cloud base. Bounds are faces.
    support = (channels[0] > 0.0005) | (channels[3] > 0)
    regions = nd.find_objects(support.astype(np.uint8))
    if len(regions) != 1:
        raise ValueError(f"empty plume {path}")
    lo, hi = np.array([(s.start, s.stop) for s in regions[0]]).T
    if min(lo.min(), (np.array(q.shape) - hi).min()) < 1:
        raise ValueError(f"touches domain wall {path}")
    stride = (hi - lo) / (BRICK - 2 * BORDER)
    corner = lo - BORDER * stride
    # Align sample centres and account for the box filtering already
    # provided by the original voxel. No loss of mass at a cropped edge.
    sigma = 0.48 * np.sqrt(np.maximum(0, stride**2 - 1))
    transform = np.diag(stride)
    offset = corner + 0.5 * stride - 0.5
    output = np.empty((*BRICK, 4), dtype=np.uint8)
    for i, channel in enumerate(channels):
        source = nd.gaussian_filter(channel, sigma, mode="constant")
        samples = nd.affine_transform(source, transform, offset, output_shape=tuple(BRICK),
                                      order=1, mode="constant", prefilter=False)
        output[..., i] = np.clip(samples * 255 + 0.5, 0, 255)
    dimensions = (stride * BRICK * spacing)[::-1]
    origin = (base - corner[0]) * spacing
    # Check material monotonicity, as well as the retained integral in
    # physical units. This also catches transposed or lost axes.
    retained = output[..., 0].sum() * stride.prod() / (255 * channels[0].sum(dtype=np.float64))
    if not 0.96 < retained < 1.04 or np.any(output[..., 1:3] > output[..., 0:1]):
        raise ValueError(f"invalid remap {path}, profile integral ratio {retained}")
    return output, (*dimensions, origin), retained


def bake(directory):
    atlas = np.zeros((*(BRICK * GRID), 4), dtype=np.uint8)
    bounds = [
        "// Generated by tools/clouds/atlas.py. Metres per tile (X, Z, Y),",
        "// then the altitude of the physical base above the bottom face.",
        "const vec4 CLOUD_BOX[32] = vec4[32](",
    ]
    for index in range(int(GRID.prod())):
        brick, box, retained = encode(directory / f"{index}.npz")
        offset = np.asarray(np.unravel_index(index, tuple(GRID))) * BRICK
        atlas[tuple(slice(a, b) for a, b in zip(offset, offset + BRICK))] = brick
        xyz = ", ".join(f"{x:.4f}" for x in box)
        bounds.append(f"    vec4({xyz})" + ("," if index < 31 else ""))
        print(f"{index:2}  {xyz}  P ratio {retained:.5f}", flush=True)
    bounds.append(");\n")
    # Empty filename and zero timestamp make the result path-independent.
    result = io.BytesIO()
    with gzip.GzipFile(filename="", fileobj=result, mode="wb", compresslevel=6, mtime=0) as stream:
        stream.write(atlas)
    return result.getvalue(), "\n".join(bounds).encode("ascii")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path, help="directory with 0.npz through 31.npz")
    parser.add_argument("renderer", type=Path, help="output root for renderer assets")
    parser.add_argument("--check", action="store_true", help="compare without changing files")
    args = parser.parse_args()
    data, bounds = bake(args.source)
    for file, body in (("sky/clouds/thermals.gz", data), ("programs/cloud_bounds.glsl", bounds)):
        path = args.renderer / file
        if args.check:
            saved = path.read_bytes()
            same = gzip.decompress(saved) == gzip.decompress(body) if file.endswith(".gz") else saved == body
            if not same:
                raise ValueError(f"asset mismatch {path}")
        else:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(body)
        print(file, len(body), hashlib.sha256(body).hexdigest())


if __name__ == "__main__":
    main()
