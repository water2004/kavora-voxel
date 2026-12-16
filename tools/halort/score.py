"""Score unit-light radiance before atmosphere, highlight rolloff and display mapping."""
import argparse
import csv
import json

import numpy as np

from infer import WORK
from stage import CAMERAS, VERIFICATION, DEEPER

METHODS = ["current", "official", "fitted", "split"]


def read_pt(folder, name):
    trace = json.loads((folder / "trace.json").read_text(encoding="utf8"))
    data = np.fromfile(folder / (name + ".ptdata"), "<f4").reshape(-1,16)
    radiance = (data[:, 12].astype(np.float64)+data[:, 13])/trace["spp"]
    if not np.isfinite(radiance).all() or not radiance.sum() > 0:
        raise ValueError(f"Invalid reference {name}")
    return data, radiance


def row(camera, verify):
    name = camera + ".640x360"
    raw, reference = read_pt(WORK / "paths", name)
    # Only this evaluation reads the previous renderer's radiance, for its
    # baseline score and its *single* scattering in the split composition.
    current = np.fromfile(WORK / "pairs" / (name+".pairs"), "<f4").reshape(-1,16)
    first = current[:, 13]
    opacity = raw[:, 14]
    def prediction(folder):
        value = np.fromfile(WORK / folder / (name+".f32"), "<f4")
        if not np.isfinite(value).all() or value.shape != opacity.shape:
            raise ValueError(f"Invalid output {folder}/{name}")
        return opacity * value
    estimates = [current[:, 12]+first, prediction("direct"), prediction("fitted"), prediction("multi")+first]
    if verify:
        independent, truth = read_pt(WORK / "verification", name)
        np.testing.assert_allclose(independent[:,14].mean(), opacity.mean(), rtol=1e-3)
        estimates.append(reference)
    else:
        truth = reference
    return np.array([truth.sum(), *[np.abs(y-truth).sum() for y in estimates],
                     *[(y-truth).sum() for y in estimates]])


def export_reference(verify):
    # The renderer integrates interaction probability once along its own
    # primary ray, so replay the conditional response, not premultiplied L.
    dest = WORK / "reference"
    dest.mkdir(exist_ok=True)
    for camera in CAMERAS.split(","):
        folder = "verification" if verify and camera in VERIFICATION.split(",") else "paths"
        name = camera + ".640x360"
        data, truth = read_pt(WORK / folder, name)
        probability = data[:, 14]
        conditional = np.divide(truth, probability, out=np.zeros_like(truth), where=probability>0)
        conditional.astype("<f4").tofile(dest / (name+".f32"))


def compare_depth():
    with (WORK / "depth.csv").open("w", newline="") as f:
        w = csv.writer(f)
        w.writerow(["camera", "energy48", "energy128", "relative_change"])
        for camera in DEEPER.split(","):
            name = camera + ".640x360"
            a, short = read_pt(WORK / "paths", name)
            b, long = read_pt(WORK / "depth128", name)
            np.testing.assert_allclose(a[:,14].mean(), b[:,14].mean(), rtol=1e-3)
            w.writerow([camera, short.sum(), long.sum(), long.sum()/short.sum()-1.])


def evaluate(verify):
    methods = METHODS + (["pt512"] if verify else [])
    names = (VERIFICATION if verify else CAMERAS).split(",")
    values = np.stack([row(camera, verify) for camera in names])
    with (WORK / ("verify.csv" if verify else "validation.csv")).open("w", newline="") as f:
        writer = csv.writer(f)
        writer.writerow(["scene", "reference_sum"]+[f"{method}_{stat}" for stat in ("nL1", "bias") for method in methods])
        print("relative L1", *methods)
        for name, scores in zip(names+["aggregate"], [*values, values.sum(axis=0)]):
            ratios = scores[1:] / scores[0]
            writer.writerow([name, scores[0], *ratios])
            print(name, np.round(ratios[:len(methods)], 4))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--verify", action="store_true")
    parser.add_argument("--reference-only", action="store_true")
    parser.add_argument("--deeper", action="store_true")
    args = parser.parse_args()
    if args.deeper:
        compare_depth()
    else:
        export_reference(args.verify)
        if not args.reference_only:
            evaluate(args.verify)
