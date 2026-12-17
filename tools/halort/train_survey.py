"""Train from the published directional weights until fixed validation views plateau."""
import argparse
import copy
import csv
import hashlib
import json
import math
import random
import time
from pathlib import Path

import torch
import joint

from adapt import examples, student
from survey import DATA, SAMPLES

SEED = 3729


def paths(data, split):
    trace = json.loads((data / "trace.json").read_text())
    if trace["spp"] != SAMPLES:
        raise ValueError("The weather survey requires 4096 spp labels")
    w, h = trace["image"]
    views = json.loads((data / "views.json").read_text())
    names = [v["name"] for v in views if v["split"] == split]
    if not names or len(set(names)) != len(names) or not all(n.startswith(split) for n in names):
        raise ValueError(f"Invalid split {split}")
    return [data / f"{name}.{w}x{h}.ptdata" for name in names]


def prepare_data(files, mode):
    if mode == "joint":
        return joint.prepare(files)
    # Keep the actual target and interaction probability in FP32. One
    # resident tensor avoids decoding maps or running IO in the training loop.
    data = None
    count = 0
    for file in files:
        sample = examples(file, mode == "multi", angles=mode != "fitted")
        if not sample[-1].any():
            continue
        if data is None:
            data = torch.empty((len(files), *sample.shape), device="cuda",
                               dtype=sample.dtype, memory_format=torch.channels_last)
        data[count].copy_(sample)
        count += 1
    if not count:
        raise ValueError("All input rays missed")
    print(f"{count}/{len(files)} nonempty views, {int((data[:count,-1]>0).sum())} cloud pixels", flush=True)
    return data[:count]


def errors(net, images):
    if images.shape[1] == 16:
        return joint.errors(net, images)
    x, truth, interaction = images[:, :-2], images[:, -2:-1], images[:, -1:]
    prediction = net(x.contiguous(memory_format=torch.channels_last)).float() * interaction
    return joint.radiance_error(prediction, truth).sum(), interaction.sum(), prediction, truth


@torch.inference_mode()
def measure(net, data, batch):
    # Replay the entire deterministic split. Do not normalise each camera
    # separately, or nearly empty views would dominate the result.
    acc = torch.zeros(5, device="cuda", dtype=torch.float64)
    with torch.autocast("cuda", dtype=torch.bfloat16):
        for part in data.split(batch):
            e, size, pred, truth = errors(net, part)
            pred = pred.clamp_min(0)
            acc += torch.stack([e, size, (pred-truth).abs().sum(), truth.sum(), pred.sum()])
    e, size, ae, target, estimate = acc.tolist()
    return e/size, ae/target, estimate/target-1


class Backward:
    """Record only forward + backward. The optimiser and schedule stay eager."""
    def __init__(self, net, example, graph):
        self.net = net
        self.input = example.clone(memory_format=torch.channels_last)
        self.graph = None
        if graph:
            # Discard warm-up gradients. No batch statistics or optimizer
            # state are updated until the first real training step.
            for _ in range(3):
                self.backward()
            self.graph = torch.cuda.CUDAGraph()
            with torch.cuda.graph(self.graph):
                self.loss = self.backward()

    def backward(self):
        self.net.zero_grad(set_to_none=True)
        with torch.autocast("cuda", dtype=torch.bfloat16):
            e, size, _, _ = errors(self.net, self.input)
            loss = e/size.clamp_min(1.)
        loss.backward()
        torch.nn.utils.clip_grad_norm_(self.net.parameters(), 1.)
        return loss.detach()

    def step(self, batch):
        self.input.copy_(batch)
        if self.graph is None:
            return self.backward()
        self.graph.replay()
        return self.loss


def atomic_save(state, path):
    temp = path.with_suffix(".part")
    torch.save(state, temp)
    temp.replace(path)


def log(folder, history):
    name = folder / "curve.csv"
    with name.with_suffix(".tmp").open("w", encoding="utf8", newline="") as f:
        w = csv.DictWriter(f, list(history[0]))
        w.writeheader()
        w.writerows(history)
    name.with_suffix(".tmp").replace(name)
    row = history[-1]
    print(f"epoch {row['epoch']}  step {row['step']}  lr {row['lr']:.2g}  "
          f"train {row['train_loss']:.6f}  valid {row['valid_loss']:.6f}  "
          f"valid nL1 {row['valid_nL1']:.4%}  {row['event']}  {row['seconds']:.1f}s", flush=True)


def train(args, mode):
    data = args.folder.resolve()
    dest = data / mode
    dest.mkdir(exist_ok=True)
    select = (lambda split: joint.inputs(paths,data,split)) if mode=="joint" else (lambda split: paths(data,split))
    files = select("train")
    validation = select("valid")
    digest = hashlib.sha256()
    manifests = [root/name for root in sorted({f.parent for f in files}) for name in ("trace.json","views.json")]
    if mode=="joint":
        manifests.append(DATA/"angular/weights.pt")
        manifests.append(Path(joint.__file__))
    if args.init:
        manifests.append(args.init)
    for f in [*manifests, *files, *validation]:
        digest.update(f.read_bytes())
    settings = dict(digest=digest.hexdigest(), mode=mode, batch=args.batch, patience=args.patience,
                    tolerance=args.tolerance, lr=args.lr, floor=args.floor, decay=args.decay, seed=SEED)
    checkpoint = dest / "resume.pt"
    rng = random.Random(SEED)
    torch.manual_seed(SEED)
    print(mode, settings, torch.cuda.get_device_name(), flush=True)
    net = (joint.build() if mode=="joint" else student(mode != "fitted")).train()
    if args.init:
        net.load_state_dict(torch.load(args.init,weights_only=True,map_location="cpu"))
    ema = copy.deepcopy(net).requires_grad_(False).eval()
    opt = torch.optim.AdamW(net.parameters(), lr=args.lr, fused=True)
    epoch, step, stale = 0, 0, 0
    anchor, best = math.inf, math.inf
    history = []
    if checkpoint.exists():
        state = torch.load(checkpoint, weights_only=True, map_location="cpu")
        if settings != state["settings"]:
            raise ValueError("The dataset or settings changed. Use a different output folder.")
        if state["done"]:
            print(f"Validation plateau already recorded. Best step {state['best_step']}", flush=True)
            return
        net.load_state_dict(state["net"])
        ema.load_state_dict(state["ema"])
        opt.load_state_dict(state["opt"])
        rng.setstate(state["rng"])
        if mode == "joint":
            shift_rng = state["shift_rng"]
        epoch, step, stale = state["epoch"], state["step"], state["stale"]
        anchor, best, best_step = state["anchor"], state["best"], state["best_step"]
        history = state["history"]
        del state
    training = prepare_data(files, mode)
    valid = prepare_data(validation, mode)
    n = len(training)
    batch = args.batch
    if n < batch:
        raise ValueError("Fewer usable views than the batch size")
    elapsed = history[-1]["seconds"] if history else 0.
    then = time.monotonic()
    backward = Backward(net, training[:batch], not args.eager)
    # Graph warmup also draws offsets. Restore the next pair only after capture.
    if history and mode == "joint":
        torch.cuda.set_rng_state(shift_rng)
    # The exponential average spans a fraction of one shuffle, so a
    # particularly bright rim near the end cannot select a checkpoint.
    ema_rate = -math.expm1(-4*batch/n)
    shadow, live = list(ema.parameters()), list(net.parameters())
    print("GPU peak MiB", round(torch.cuda.max_memory_allocated()/2**20), flush=True)
    done = False
    while not done:
        lr = opt.param_groups[0]["lr"]
        if history:
            epoch += 1
            order = list(range(n))
            rng.shuffle(order)
            # Only the short final minibatch needs padding. Rotate the
            # duplicated views with the permutation every epoch.
            order.extend(order[:(-n)%batch])
            loss_sum = torch.zeros((), device="cuda")
            for start in range(0, len(order), batch):
                group = torch.stack([training[i].flip(-1) if rng.random() < .5 else training[i]
                                     for i in order[start:start+batch]])
                loss_sum += backward.step(group)
                opt.step()
                with torch.no_grad():
                    torch._foreach_lerp_(shadow, live, ema_rate)
                step += 1
            if not torch.isfinite(loss_sum):
                raise FloatingPointError(f"Nonfinite loss at epoch {epoch}")
        valid_loss, valid_nl1, bias = measure(ema, valid, batch)
        train_loss, train_nl1, _ = measure(ema, training, batch)
        if not all(map(math.isfinite, [valid_loss, valid_nl1, bias, train_loss, train_nl1])):
            raise FloatingPointError("Non-finite validation result")
        event = "hold"
        if valid_loss < best:
            event = "best"
            best, best_step = valid_loss, step
            atomic_save(ema.state_dict(), dest / "weights.pt")
        if valid_loss < anchor*(1.-args.tolerance):
            anchor, stale = valid_loss, 0
        else:
            stale += 1
        if stale >= args.patience:
            if lr <= args.floor:
                done = True
                event += "+plateau"
            else:
                for group in opt.param_groups:
                    group["lr"] = max(args.floor, lr*args.decay)
                stale = 0
                event += "+reduce"
        history.append(dict(epoch=epoch, step=step, lr=lr, train_loss=train_loss, train_nL1=train_nl1,
                            valid_loss=valid_loss, valid_nL1=valid_nl1, valid_bias=bias, event=event,
                            best_step=best_step, seconds=round(elapsed+time.monotonic()-then, 2)))
        atomic_save(dict(settings=settings, net=net.state_dict(), ema=ema.state_dict(), opt=opt.state_dict(),
                         shift_rng=torch.cuda.get_rng_state() if mode == "joint" else None,
                         rng=rng.getstate(), epoch=epoch, step=step, stale=stale, anchor=anchor, best=best,
                         best_step=best_step, history=history, done=done), checkpoint)
        log(dest, history)
    print(mode, "validation plateau. Best", best_step, best, flush=True)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--folder", type=Path, default=DATA)
    p.add_argument("--mode", choices=["multi", "fitted", "angular", "joint", "all"], default="all")
    p.add_argument("--init",type=Path,help="Fine-tune compatible weights with a fresh optimizer")
    p.add_argument("--batch", type=int, default=2)
    p.add_argument("--patience", type=int, default=5)
    p.add_argument("--tolerance", type=float, default=.002)
    p.add_argument("--lr", type=float, default=2e-4)
    p.add_argument("--floor", type=float, default=2e-6)
    p.add_argument("--decay", type=float, default=.2)
    p.add_argument("--eager", action="store_true", help="Disable CUDA graph replay")
    args = p.parse_args()
    if args.init and args.mode=="all":
        p.error("Select a single architecture for --init")
    if not (0 < args.floor <= args.lr and 0 < args.decay < 1 and 0 <= args.tolerance < 1
            and args.patience > 0 and args.batch > 0):
        p.error("Invalid training settings")
    with torch.cuda.stream(torch.cuda.Stream()):
        for name in (["multi", "fitted", "angular"] if args.mode == "all" else [args.mode]):
            train(args, name)
            if name=="joint":
                joint.report(args.folder.resolve(),paths)
