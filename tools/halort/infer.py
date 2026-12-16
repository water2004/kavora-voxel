"""Evaluate the original HaloRT directional branch on Minecraft cloud profiles."""
import argparse
import csv
import hashlib
import importlib.util
import sys
from pathlib import Path
from types import ModuleType
from unittest.mock import patch

import numpy as np
import torch
import torch.nn.functional as F

WORK = Path(__file__).resolve().parents[2] / ".dev" / "halo"
WEIGHT_SHA256 = "2c92bb70dd0a730c2b0c384c6fce66b764a02041ba3c6e1aed4a05f3839b325f"


def model(dtype=torch.float16):
    package = WORK / "HaloRT" / "halort"
    weights = package / "pretrained" / "halo_dir.pt"
    if hashlib.sha256(weights.read_bytes()).hexdigest() != WEIGHT_SHA256:
        raise ValueError("Unexpected checkpoint. Check the HaloRT revision.")
    # Load the authors' exact PyTorch definitions. Never instantiate their rdv
    # scene/camera classes. Minecraft supplies all ray data and composition.
    spec = importlib.util.spec_from_file_location("halo_model", package / "_modeling.py")
    mod = importlib.util.module_from_spec(spec)
    with patch.dict(sys.modules, {"rdv": ModuleType("rdv")}):
        spec.loader.exec_module(mod)
    net = mod.HaloScatNet2._build_model()
    state = torch.load(weights, map_location="cpu", weights_only=True)
    net.load_state_dict(mod.unwrap_model_parameters(state), strict=True)
    return net.eval().to(device="cuda", dtype=dtype, memory_format=torch.channels_last)


def load(path):
    _, dimensions, _ = path.name.rsplit(".", 2)
    w, h = map(int, dimensions.split("x"))
    raw = np.fromfile(path, dtype="<f4").reshape(h, w, 16 if path.suffix in (".ptdata", ".pairs") else 8)
    if not np.isfinite(raw).all() or (np.diff(raw[:, :, :4], axis=2) < 0).any():
        raise ValueError(f"Invalid ray profile {path}")
    return torch.from_numpy(raw).cuda()


def encode(raw, metres):
    depth = raw[..., :4] / metres
    tau, g, visibility, albedo = raw[..., 4:].unbind(-1)
    features = torch.cat([
        torch.log1p(.2 * depth[..., :1]), depth.diff(dim=-1).clamp_min(0).pow(.25),
        torch.stack([-torch.expm1(-.2 * tau), g, visibility, albedo.pow(2*tau*(1-albedo*g))], -1)
    ], -1)
    # Misses are *all* zero, including the albedo channel.
    features = torch.where((tau > 0).unsqueeze(-1), features, 0.)
    return features.permute(2, 0, 1).unsqueeze(0).half().contiguous(memory_format=torch.channels_last)


def alignment(net):
    # Each local attention stage must fit an integer number of blocks.
    import math
    factors = [net.downsample_factor * net.mid_attn.block_h]
    for level, (_, _, attention, _) in enumerate(net.downs):
        if hasattr(attention, "block_h"):
            factors.append((1 << level) * attention.block_h)
    return math.lcm(*factors)


def padded(x, step):
    h, w = x.shape[-2:]
    ah, aw = -h % step, -w % step
    pad = aw//2, aw-aw//2, ah//2, ah-ah//2
    return F.pad(x, pad, mode="replicate"), (slice(pad[2], pad[2]+h), slice(pad[0], pad[0]+w))


@torch.inference_mode()
def main(args):
    net = model()
    count = sum(p.numel() for p in net.parameters())
    print(torch.__version__, torch.cuda.get_device_name(), count, "parameters, alignment", alignment(net))
    folder = WORK / args.output
    folder.mkdir(parents=True, exist_ok=True)
    rows = []
    for path in sorted((WORK / args.input).glob("*.features")):
        raw = load(path)
        x, crop = padded(encode(raw, args.metres), alignment(net))
        pred = net(x)[0, 0][crop].float().cpu().numpy()
        if not np.isfinite(pred).all():
            raise ValueError(f"Non-finite response for {path.name}")
        tau = raw[..., 4].cpu().numpy()
        mask = tau > .01
        # This is the conditional source for a white unit-irradiance light.
        # The game's volume integrator applies interaction probability once.
        value = np.where(tau > 0, np.maximum(pred, 0), 0)
        value.astype("<f4").tofile(folder / (path.stem + ".f32"))
        q = np.percentile(pred[mask], [5, 50, 95, 99, 100]) if mask.any() else np.zeros(5)
        rows.append([path.stem, mask.sum(), ((pred < 0) & mask).sum(), *q])
        print(rows[-1][0], mask.sum(), rows[-1][2], np.round(q, 4), flush=True)
    if not rows:
        raise RuntimeError("No profiles. Run the capture client first.")
    with (folder / "responses.csv").open("w", newline="") as f:
        writer = csv.writer(f)
        writer.writerow(["scene", "rays", "negative", "p05", "p50", "p95", "p99", "max"])
        writer.writerows(rows)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--metres", type=float, default=2000., help="world metres per model-space unit")
    parser.add_argument("--input", default="frames")
    parser.add_argument("--output", default="direct")
    main(parser.parse_args())
