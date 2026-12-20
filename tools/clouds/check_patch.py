"""Check a small stationary feature in the original PNG sequence.

Use the same box for each capture. This measures contrast changes in the
image, including genuine wind motion. It does not estimate an optical flow.
"""
import argparse
import csv
import json
import sys
from pathlib import Path

import numpy as np
from PIL import Image


def measure(directory, scene, box, skip, lag):
    metadata = json.loads((directory / "run.json").read_text("utf-8-sig"))
    if scene not in metadata["scenes"].split(",") or metadata["profile"]:
        raise ValueError(f"{directory}: expected a capture for {scene}")
    files = sorted((directory / "png").glob(f"{scene}-*.png"))
    if len(files) <= skip + max(lag, 2):
        raise ValueError(f"{directory}: too few frames")
    left, top, right, bottom = box
    if not (0 <= left < right <= metadata["width"] and 0 <= top < bottom <= metadata["height"]):
        raise ValueError("Box must lie inside the original PNG")
    frames = []
    for i, path in enumerate(files):
        if path.name != f"{scene}-{i:03d}.png":
            raise ValueError(f"Missing or unordered frame before {path}")
        if i < skip:
            continue
        with Image.open(path) as image:
            if image.size != (metadata["width"], metadata["height"]):
                raise ValueError(f"Unexpected dimensions in {path}")
            frames.append(np.asarray(image.crop(box).convert("L"), dtype=np.float32))
    return statistics(np.stack(frames), lag)


def statistics(v, lag):
    def rms(x):
        return round(float(np.sqrt(np.mean(x*x, dtype=np.float64))), 4)

    return (len(v), round(float(np.mean(v)), 3), rms(v[1:] - v[:-1]),
            rms(np.diff(v, n=2, axis=0)), rms(v[lag:] - v[:-lag]))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("runs", nargs="+", type=Path)
    parser.add_argument("--scene", default="cloud_hover_lock,cloud_hover")
    parser.add_argument("--box", nargs=4, type=int, required=True,
                        metavar=("LEFT", "TOP", "RIGHT", "BOTTOM"))
    parser.add_argument("--skip", type=int, default=24)
    parser.add_argument("--lag", type=int, default=64)
    args = parser.parse_args()
    if args.skip < 0 or args.lag <= 0:
        parser.error("Require skip >= 0 and lag > 0")
    output = csv.writer(sys.stdout, lineterminator="\n")
    output.writerow(("run", "scene", "frames", "mean", "delta_rms",
                     "second_difference_rms", f"lag{args.lag}_rms"))
    for run in args.runs:
        for name in args.scene.split(","):
            output.writerow((run.name, name, *measure(run, name, args.box, args.skip, args.lag)))
