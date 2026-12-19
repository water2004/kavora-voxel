"""Audit source fields and compare two solver builds without rendering any frames."""

import argparse
import csv
import hashlib
import json
import sys
from pathlib import Path

import numpy as np
from scipy import ndimage as nd

from convection import N, SYSTEMS


def load(path, cfg):
    with np.load(path, allow_pickle=False) as data:
        q, v = data["liquid"], data["velocity_y"]
        for field in (q, v):
            if (
                field.shape != (N,) * 3
                or field.dtype != np.float32
                or not field.flags.c_contiguous
                or not np.isfinite(field).all()
            ):
                raise ValueError(f"{path} contains an invalid volume")
        if q.min() < 0 or q.max() <= 0.065 or v.max() <= 0:
            raise ValueError(f"{path} contains no updraft, negative or insufficient water")
        if (
            int(data["family"]) != cfg.family
            or int(data["source_timestep"]) != cfg.duration
            or data["voxel_size_m"] != np.float32(cfg.pitch)
        ):
            raise ValueError(f"{path} has incompatible metadata")
        wet = q > 0.065
        region = nd.find_objects(wet.astype(np.uint8))[0]
        bounds = np.array([[s.start for s in region], [s.stop for s in region]])
        if np.any(bounds[0] == 0) or np.any(bounds[1] == N):
            raise ValueError(f"{path} reaches a wall")
        extent = (bounds[1] - bounds[0])[[2, 0, 1]] * cfg.pitch
        np.testing.assert_array_equal(data["bounds_yzx"], bounds)
        np.testing.assert_array_equal(data["extent_xyz_m"], extent.astype(np.float32))
        return q, v, wet, bounds, extent


def measure(wet, bounds):
    y, end = bounds[:, 0]
    height = end - y
    top = wet[y + int(0.71 * height) : end]
    trunk = wet[y + int(0.18 * height) : y + int(0.55 * height)]
    top_mask = top.any(axis=0)
    unsupported = top_mask & ~trunk.any(axis=0)
    # Reject isolated 1-2 cell streaks before counting separate wet layers.
    columns = nd.binary_opening(wet, structure=np.ones((3, 1, 1), bool))
    runs = np.count_nonzero(columns[1:] & ~columns[:-1], axis=0)
    return dict(
        crown=round(float(top.sum() / wet.sum()), 4),
        overhang=round(float(unsupported.sum() / top_mask.sum()), 4),
        layers=round(float((runs[wet.any(axis=0)] > 1).mean()), 4),
    )


def check_trace(path, cfg, q, v, wet, bounds):
    trace = json.loads(path.read_text(encoding="utf-8"))
    steps = list(range(2, cfg.duration + 1, 2))
    if cfg.duration % 2:
        steps.append(cfg.duration)
    if [point["step"] for point in trace] != steps:
        raise ValueError(f"missing trajectory samples in {path}")
    last = trace[-1]
    if (
        last["wet"] != int(wet.sum())
        or last["bounds"] != bounds.tolist()
        or last["water"] != round(float(q.sum(dtype=np.float64)), 3)
        or last["peak_lift"] != round(float(v.max()), 3)
    ):
        raise ValueError(f"trajectory does not match {path.with_suffix('.npz')}")


def audit(args, index, distinct):
    cfg = SYSTEMS[index]
    path = args.output / f"{index}.npz"
    q, v, wet, bounds, extent = load(path, cfg)
    digest = hashlib.sha256(memoryview(q)).digest()
    if digest in distinct:
        raise ValueError(f"duplicate liquid fields {index} and {distinct[digest]}")
    distinct[digest] = index
    if args.trace:
        check_trace(path.with_suffix(".json"), cfg, q, v, wet, bounds)
    width, height, depth = extent
    row = dict(
        index=index,
        name=cfg.name,
        steps=cfg.duration,
        width_m=round(width, 1),
        height_m=round(height, 1),
        depth_m=round(depth, 1),
        aspect=round(max(width, depth) / height, 3),
        margin=int(min(*bounds[0], *(N - bounds[1]))),
        **measure(wet, bounds),
    )
    if args.compare:
        ref, ref_v, other, _, _ = load(args.compare / path.name, cfg)
        error = np.abs(q - ref).sum(dtype=np.float64) / ref.sum(dtype=np.float64)
        row.update(
            exact=int(np.array_equal(q, ref) and np.array_equal(v, ref_v)),
            liquid_l1=round(float(error), 7),
            iou=round(float((wet & other).sum() / (wet | other).sum()), 7),
        )
    return row


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--index", nargs="+", type=int, choices=range(len(SYSTEMS)))
    parser.add_argument("--trace", action="store_true", help="require matching trajectories")
    parser.add_argument(
        "--compare", type=Path, help="reference directory for reporting deviations"
    )
    args = parser.parse_args()
    distinct = {}
    rows = [audit(args, idx, distinct) for idx in args.index or range(len(SYSTEMS))]
    writer = csv.DictWriter(sys.stdout, fieldnames=rows[0].keys(), lineterminator="\n")
    writer.writeheader()
    writer.writerows(rows)


if __name__ == "__main__":
    main()
