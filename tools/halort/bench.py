"""GPU-only, fixed-input timings. No disk I/O or CPU transfers in the timed region."""
import csv
import gc
import numpy as np
import torch
import torch.nn.functional as F
from infer import WORK, alignment, encode, load, model, padded


def measure(fn, groups=21, repeats=3):
    for _ in range(6):
        fn()
    torch.cuda.synchronize()
    pairs = [(torch.cuda.Event(enable_timing=True), torch.cuda.Event(enable_timing=True))
             for _ in range(groups)]
    for begin, end in pairs:
        begin.record()
        for _ in range(repeats):
            fn()
        end.record()
    torch.cuda.synchronize()
    samples = [a.elapsed_time(b)/repeats for a, b in pairs]
    return [round(float(v), 4) for v in np.percentile(samples, [50, 90])]


def replay(net, x, eager):
    torch.cuda.empty_cache()
    torch.cuda.reset_peak_memory_stats()
    start = torch.cuda.memory_allocated()
    for _ in range(5):
        ref = net(x)
    g = torch.cuda.CUDAGraph()
    with torch.cuda.graph(g, stream=torch.cuda.current_stream()):
        y = net(x)
    g.replay()
    torch.cuda.synchronize()
    peak = (torch.cuda.max_memory_allocated()-start) / 2**20
    torch.testing.assert_close(y, ref, atol=1e-3, rtol=1e-3)
    graph = measure(g.replay)
    ordinary = measure(lambda: net(x)) if eager else ["", ""]
    return graph + ordinary + [round(peak, 2)]


@torch.inference_mode()
def bench():
    torch.manual_seed(9)
    print(torch.__version__, torch.cuda.get_device_name(), flush=True)
    raw = load(next((WORK / "frames").glob("cloud_rim.*.features")))
    base = model()
    features = encode(raw, 2000.)
    exact, _ = padded(features, alignment(base))
    with (WORK / "bench.csv").open("w", newline="") as f:
        writer = csv.writer(f)
        writer.writerow(["weights", "width", "params", "x", "y", "graph_p50_ms", "graph_p90_ms",
                         "eager_p50_ms", "eager_p90_ms", "peak_extra_torch_mib"])
        # Width controls are untrained. Hold input, depth, attention and batch
        # fixed. They are never used to produce Minecraft screenshots.
        for width in (16, 8, 32, 16):
            control = width != 16
            if control:
                net = type(base)(channels=8, dim=width, out_dim=1, attn_heads=4, attn_dim_head=4,
                                 dim_mults=(1, 1, 1, 2, 2, 4, 4), attn_modes=(0, 0, 0, 2, 0, 2, 0),
                                 use_linear_layers=False)
                net.eval().to(device="cuda", dtype=torch.float16, memory_format=torch.channels_last)
            else:
                net = base
            sizes = [(512, 512), exact.shape[-2:]]
            if not control:
                sizes += [(256, 256), (256, 512), (512, 1024), (768, 1024)]
            for h, w in sizes:
                x = exact if (h, w) == exact.shape[-2:] else F.interpolate(features, (h, w), mode="nearest")
                x = x.contiguous(memory_format=torch.channels_last)
                times = replay(net, x, eager=(h, w) == exact.shape[-2:])
                row = ["random" if control else "official", width, sum(p.numel() for p in net.parameters()), w, h, *times]
                print(*row, flush=True)
                writer.writerow(row)
                f.flush()
            del net
            gc.collect()


if __name__ == "__main__":
    with torch.cuda.stream(torch.cuda.Stream()):
        bench()
