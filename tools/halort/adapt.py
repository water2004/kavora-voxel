"""Independent full-width HaloRT fine-tunes. Only Monte Carlo files can be training targets."""
import argparse
import json
import math
import random
import time
from pathlib import Path

import numpy as np
import torch
from torch import nn
import torch.nn.functional as F

from infer import WORK, alignment, encode, load, model, padded
from stage import CAMERAS, training_views


def student(split):
    net = model(torch.float32)
    if split:
        # Keep every original coefficient. Append four zero-initialised
        # inputs for scattering angle, view and sun elevation and phase.
        old = net.init_conv
        extra = nn.Conv2d(old.in_channels+4, old.out_channels, old.kernel_size,
                          padding=old.padding, device="cuda")
        with torch.no_grad():
            extra.weight.zero_()
            extra.weight[:, :old.in_channels].copy_(old.weight)
            extra.bias.copy_(old.bias)
        net.init_conv = extra
    return net.to(memory_format=torch.channels_last)


def condition(raw, split):
    x = encode(raw[..., :8], 2000.).float()
    if split:
        angles = raw[..., 8:12] * (raw[..., 4:5] > 0)
        x = torch.cat((x, angles.permute(2, 0, 1)[None]), dim=1)
    return x.contiguous(memory_format=torch.channels_last)


def path_data(path):
    if path.suffix != ".ptdata":
        raise ValueError("Training requires an independent Vulkan path-traced capture")
    settings = json.loads((path.parent / "trace.json").read_text(encoding="utf8"))
    spp = int(settings["spp"])
    raw = load(path)
    raw[..., 12:14] /= spp
    raw[..., 15] /= spp
    torch.testing.assert_close(raw[..., 14], -torch.expm1(-raw[..., 4]), atol=1e-6, rtol=1e-6)
    if (raw[..., 12:] < 0).any() or (raw[..., 15]+1e-4 < .999*raw[..., 12].square()).any():
        raise ValueError(f"Invalid path estimates {path.name}")
    return raw


def examples(path, split, *, angles=None):
    raw = path_data(path)
    target = raw[..., 12] if split else raw[..., 12]+raw[..., 13]
    features = condition(raw, split if angles is None else angles)
    return torch.cat((features[0], target[None], raw[..., 14][None]), dim=0)


def batch(data, side, rng):
    _, h, w = data[0].shape
    pieces = []
    for _ in range(2):
        frame = rng.choice(data)
        i, j = rng.randrange(h-side+1), rng.randrange(w-side+1)
        crop = frame[:, i:i+side, j:j+side]
        pieces.append(crop.flip(-1) if rng.random() < .5 else crop)
    return torch.stack(pieces).contiguous(memory_format=torch.channels_last)


def compress(x):
    # HaloRT §4.4. Sign matters for negative values of the linear output.
    return torch.sign(x)*torch.log1p(99.*x.abs())/math.log(100.)


def fit(net, steps, split, destination):
    # Enumerate only the generated training views. No glob across evaluation
    # scenes, renderer captures or checkpoints from another experiment.
    paths = [WORK / "paths" / f"fit{i}.640x360.ptdata" for i in range(len(training_views()))]
    data = [examples(p, split) for p in paths]
    rng = random.Random(3729)
    side = alignment(net)
    net.train()
    optimizer = torch.optim.AdamW(net.parameters(), lr=2e-4, fused=True)
    decay = max(1, steps*2//3)
    schedule = torch.optim.lr_scheduler.LambdaLR(optimizer, lambda n: .01**min(n/decay, 1.))
    running = torch.zeros((), device="cuda")
    then = time.monotonic()
    print(len(data), "training cameras,", sum(p.numel() for p in net.parameters()), "parameters", flush=True)
    for step in range(steps):
        b = batch(data, side, rng)
        x, target, interaction = b[:, :-2], b[:, -2:-1], b[:, -1:]
        optimizer.zero_grad(set_to_none=True)
        with torch.autocast("cuda", dtype=torch.bfloat16):
            output = net(x.contiguous(memory_format=torch.channels_last))
        pred = output.float()*interaction
        err = .6*(pred-target).abs()+.4*(compress(pred)-compress(target)).abs()
        loss = err.sum()/interaction.sum().clamp_min(1.)
        loss.backward()
        torch.nn.utils.clip_grad_norm_(net.parameters(), 1.)
        optimizer.step()
        schedule.step()
        running.add_(loss.detach())
        if (step+1) % 50 == 0 or step == steps-1:
            mean = running.item()/(step % 50+1)
            if not np.isfinite(mean):
                raise RuntimeError("Nonfinite training loss")
            print(step+1, round(mean, 6), round(time.monotonic()-then, 1), "s", flush=True)
            running.zero_()
    torch.save(net.state_dict(), destination)


@torch.inference_mode()
def evaluate(net, split, dest):
    net.eval().half()
    for camera in CAMERAS.split(","):
        name = camera + ".640x360"
        # No target, variance or visibility labels are part of this input.
        raw = load(WORK / "paths" / (name+".ptdata"))[..., :12]
        x, crop = padded(condition(raw, split).half(), alignment(net))
        y = net(x)[0, 0][crop].float()
        scalar = torch.where(raw[..., 4] > 0, y.clamp_min(0), 0.)
        if not scalar.isfinite().all():
            raise ValueError(f"Nonfinite output for {name}")
        scalar.cpu().numpy().astype("<f4").tofile(dest / (name + ".f32"))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["fitted", "multi"])
    parser.add_argument("--steps", type=int, default=1600)
    parser.add_argument("--eval", action="store_true")
    args = parser.parse_args()
    torch.manual_seed(3729)
    split = args.mode == "multi"
    dest = WORK / args.mode
    dest.mkdir(exist_ok=True)
    checkpoint = dest / "weights.pt"
    net = student(split)
    if args.eval:
        net.load_state_dict(torch.load(checkpoint, map_location="cuda", weights_only=True))
    else:
        fit(net, args.steps, split, checkpoint)
    evaluate(net, split, dest)
