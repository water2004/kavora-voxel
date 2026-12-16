"""Compare the selected weights and the previous trials against 4096 spp labels."""
import argparse
import csv
import json

import numpy as np
import torch

from adapt import condition, student
from infer import WORK, alignment, load, padded
from stage import VERIFICATION, prepare, capture
from survey import DATA, SAMPLES, launch


def blind_views():
    return [v for v in json.loads((DATA / "views.json").read_text()) if v["split"] == "blind"]


def render(mode, offline, original=False):
    folder = DATA / "replay" / ("original" if original else "blind") / mode
    folder.mkdir(parents=True, exist_ok=True)
    # Both full-response models use the same shader for composition.
    if mode == "angular":
        mode = "fitted"
    if original:
        prepare(mode)
        capture(mode, VERIFICATION, folder, folder, 40, offline)
    else:
        launch(folder, blind_views(), mode, 256, 256, 128, 48, 901327, offline)


def weights(folder, mode):
    net = student(mode != "fitted")
    net.load_state_dict(torch.load(folder / mode / "weights.pt", weights_only=True, map_location="cpu"))
    return net.half().eval()


@torch.inference_mode()
def predict(model, raw, angles):
    x, crop = padded(condition(raw[..., :12], angles).half(), alignment(model))
    response = model(x)[0, 0][crop].float().clamp_min(0)
    return torch.where(raw[..., 4] > 0, response, 0.).cpu().numpy()


def compare(group, models):
    original = group == "original"
    dest = DATA / "replay" / group
    source = WORK / "verification" if original else DATA
    pairs = WORK / "pairs" if original else dest / "renderer"
    if json.loads((source / "trace.json").read_text())["spp"] != SAMPLES:
        raise ValueError("Expected 4096 spp")
    cameras = VERIFICATION.split(",") if original else [v["name"] for v in blind_views()]
    for mode in ("fitted", "multi", "angular", "reference"):
        (dest / mode).mkdir(parents=True, exist_ok=True)
    rows = []
    for camera in cameras:
        name = camera + (".640x360" if original else ".256x256")
        data = load(source / (name + ".ptdata"))
        current = load(pairs / (name + ".pairs")).cpu().numpy()
        raw = data.cpu().numpy()
        # Catch stale replay inputs and shifted cameras. The renderer
        # profile is taken at another TAA subframe.
        tau = raw[..., 4]
        opacity = raw[..., 14]
        hit = (tau > 0) & (current[..., 4] > 0)
        np.testing.assert_allclose(current[..., 10][hit], raw[..., 10][hit], atol=1e-5)
        # Subpixel differences near the density cutoff can toggle a miss
        # (which also zeroes the lighting features). Guard both mean and peak.
        delta = np.abs(current[..., 14] - opacity)
        if delta.mean() > 1e-5 or delta.max() > 1/255:
            raise ValueError(f"Misaligned opacity for {name}: {delta.mean()}, {delta.max()}")
        np.testing.assert_allclose(opacity, -np.expm1(-tau), atol=1e-6)
        truth_higher, truth_first = raw[..., 12:14].astype(np.float64).transpose(2, 0, 1)/SAMPLES
        truth = truth_first + truth_higher
        conditional = np.divide(truth, opacity, out=np.zeros_like(truth), where=opacity > 0)
        conditional.astype("<f4").tofile(dest / "reference" / (name+".f32"))
        single = current[..., 13]
        predictions = {"renderer": current[..., 12]+single}
        for (trial, mode), model in models.items():
            out = predict(model, data, mode != "fitted")
            if not np.isfinite(out).all():
                raise FloatingPointError(name)
            if trial == "new":
                out.astype("<f4").tofile(dest / mode / (name+".f32"))
            predictions[f"{trial}_{mode}"] = out*opacity + (single if mode == "multi" else 0.)
        # Report the two contributions independently as well. These
        # residuals can cancel and should not be added to predict total L1.
        references = {key: truth for key in predictions}
        for key in ("renderer", "old_multi", "new_multi"):
            predictions[key+"_higher"] = predictions[key]-single
            references[key+"_higher"] = truth_higher
        predictions["first"] = single
        references["first"] = truth_first
        values = np.array([[references[k].sum(), np.abs(y-references[k]).sum(), (y-references[k]).sum()]
                           for k, y in predictions.items()])
        rows.append((camera, values))
    rows.append(("total", np.sum([v for _, v in rows], axis=0)))
    with (DATA / (group+".csv")).open("w", encoding="utf8", newline="") as f:
        w = csv.writer(f)
        w.writerow(["scene", "energy", *[k+"_nL1" for k in predictions], *[k+"_bias" for k in predictions]])
        for name, v in rows:
            metrics = np.divide(v[:,1:], v[:,:1], out=np.full_like(v[:,1:], np.nan), where=v[:,:1] > 0)
            w.writerow([name, v[0,0], *metrics.T.ravel()])
            print(group, name, np.round(metrics[:len(models)+1,0], 4), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--renderer", action="store_true", help="Capture the blind renderer profiles before scoring")
    parser.add_argument("--replay", action="store_true", help="Also capture the Minecraft composites")
    parser.add_argument("--angular-only", action="store_true", help="Only recapture the 12-input full model")
    parser.add_argument("--offline", action="store_true")
    args = parser.parse_args()
    if args.renderer:
        render("renderer", args.offline)
    models = {(trial, mode): weights(folder, mode) for trial, folder in [("old", WORK), ("new", DATA)]
              for mode in ("fitted", "multi")}
    models["new", "angular"] = weights(DATA, "angular")
    for group in ["blind", "original"]:
        compare(group, models)
    if args.replay:
        del models
        torch.cuda.empty_cache()
        for mode in (["angular"] if args.angular_only else ["multi", "fitted", "angular", "reference"]):
            render(mode, args.offline)
            if mode != "reference":
                render(mode, args.offline, original=True)
