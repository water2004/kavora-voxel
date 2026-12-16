"""Test alternative alignment strategies with the same trained network and features."""
import csv
import numpy as np
import torch
from torch import nn
import torch.nn.functional as F
from adapt import condition, student, path_data
from bench import replay
from infer import WORK, alignment, load, padded


class PartialWindows(nn.Module):
    """Complete boundary blocks locally, avoiding padding every high-resolution layer."""
    def __init__(self, layer):
        super().__init__()
        self.layer = layer

    def forward(self, x):
        h, w = x.shape[-2:]
        ah, aw = -h % self.layer.block_h, -w % self.layer.block_w
        if not (ah or aw):
            return self.layer(x)
        return self.layer(F.pad(x, (0, aw, 0, ah), mode="replicate"))[..., :h, :w]


def local_windows(net):
    for stage in [*net.downs, *net.ups]:
        if hasattr(stage[2], "block_h"):
            stage[2] = PartialWindows(stage[2])
    net.mid_attn = PartialWindows(net.mid_attn)


def resize(x, scale):
    if scale == 1:
        return x
    return F.interpolate(x.float(), scale_factor=scale, mode="area").half().contiguous(memory_format=torch.channels_last)


@torch.inference_mode()
def compare():
    net = student(True)
    net.load_state_dict(torch.load(WORK / "multi/weights.pt", map_location="cuda", weights_only=True))
    net.eval().half()
    scenes = []
    for path in sorted((WORK / "frames").glob("*.features")):
        raw = path_data(WORK / "paths" / path.with_suffix(".ptdata").name)
        first = load(WORK / "pairs" / path.with_suffix(".pairs").name)[..., 13]
        x = condition(raw, True).half()
        scenes.append((x, raw[..., 12]+raw[..., 13], first, raw[..., 14]))
    with (WORK / "padding.csv").open("w", newline="") as f:
        writer = csv.writer(f)
        writer.writerow(["method", "scale", "x", "y", "graph_p50_ms", "graph_p90_ms",
                         "eager_p50_ms", "eager_p90_ms", "peak_extra_torch_mib", "relative_L1"])
        for mode in ("global", "local"):
            if mode == "local":
                local_windows(net)
            step = alignment(net) if mode == "global" else net.downsample_factor
            for scale in (1, .5):
                ref, _ = padded(resize(scenes[0][0], scale), step)
                times = replay(net, ref, eager=scale == 1.)
                discrepancy, energy = 0., 0.
                for x, truth, first, interaction in scenes:
                    inputs, crop = padded(resize(x, scale), step)
                    y = net(inputs)[0, 0][crop].float().clamp_min(0)
                    if scale != 1:
                        y = F.interpolate(y[None, None], size=truth.shape, mode="bilinear", align_corners=False)[0, 0]
                    discrepancy += (interaction*y+first-truth).abs().double().sum().item()
                    energy += truth.double().sum().item()
                row = [mode, scale, ref.shape[3], ref.shape[2], *times, round(discrepancy/energy, 6)]
                assert np.isfinite(row[-1])
                print(*row, flush=True)
                writer.writerow(row)
                f.flush()


if __name__ == "__main__":
    with torch.cuda.stream(torch.cuda.Stream()):
        compare()
