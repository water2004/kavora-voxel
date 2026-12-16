"""End-to-end Windows benchmark for the 12-input directional cloud model."""
import argparse
import contextlib
import csv
from itertools import groupby
import mmap
from pathlib import Path
import shutil
import sys

from stage import HERE, SHADERS, VERIFICATION, VK, WORK, capture, prepare, replace

CLOUDS = VERIFICATION + ",forest,shore"


def worker(file, width, height, pipe):
    import torch
    import torch.nn.functional as F
    from infer import alignment, padded
    from padding import local_windows, resize
    from score_survey import weights
    from survey import DATA

    @torch.inference_mode()
    def build(mode, x):
        net = weights(DATA, "angular")
        if mode != 1:
            local_windows(net)
        step = alignment(net) if mode == 1 else net.downsample_factor

        def forward():
            buf, crop = padded(resize(x, .5 if mode == 3 else 1.), step)
            y = net(buf)[0, 0][crop].float()
            if mode == 3:
                y = F.interpolate(y[None,None], size=(height,width), mode="bilinear", align_corners=False)[0,0]
            return torch.where(x[0,4] > 0, y.clamp_min(0), 0.).contiguous()

        for _ in range(4):
            check = forward()
        graph = torch.cuda.CUDAGraph()
        with torch.cuda.graph(graph, stream=torch.cuda.current_stream()):
            out = forward()
        graph.replay()
        torch.testing.assert_close(check, out)
        return net, graph, out

    def send(code):
        pipe.write(bytes([code]))
        pipe.flush()

    with file.open("r+b") as f, mmap.mmap(f.fileno(), 0) as shared, \
            torch.inference_mode(), torch.cuda.stream(torch.cuda.Stream()):
        raw = torch.frombuffer(shared, dtype=torch.float16).view(height, width, 12)
        reply = torch.frombuffer(shared, dtype=torch.float32, count=height*width).view(height, width)
        pin = torch.cuda.cudart().cudaHostRegister(raw.data_ptr(), len(shared), 0)
        device = torch.zeros_like(raw, device="cuda")
        x = device.permute(2,0,1)[None]
        modes = {m: build(m, x) for m in (1,2,3)}
        events = [torch.cuda.Event(enable_timing=True) for _ in range(4)]
        with file.with_name("cuda.csv").open("w", newline="") as log:
            w = csv.writer(log)
            w.writerow(["variant","upload_ms","inference_ms","download_ms","pinned"])
            send(42)
            while code := sys.stdin.buffer.read(1):
                mode = code[0]
                _, graph, out = modes[mode]
                a, b, c, d = events
                a.record()
                device.copy_(raw, non_blocking=True)
                b.record()
                graph.replay()
                c.record()
                reply.copy_(out, non_blocking=True)
                d.record()
                d.synchronize()
                w.writerow([["", "full", "local", "half"][mode], a.elapsed_time(b), b.elapsed_time(c),
                            c.elapsed_time(d), int(pin)==0])
                send(mode)
            if int(pin) == 0:
                torch.cuda.cudart().cudaHostUnregister(raw.data_ptr())
        del reply, raw


def setup():
    prepare("fitted")
    shutil.copy2(HERE / "LiveTransfer.java", VK)
    java = VK / "HybridCompute.java"
    probe = VK / "HaloProbe.java"
    replace(probe, 'case "capture" -> 32;', 'case "live" -> 24;')
    replace(probe, "private int age;", "private int age;\n    final LiveTransfer live;")
    replace(probe, "int stride = switch", "live = new LiveTransfer(gpu,directory,width,height);\n        int stride = switch")
    replace(probe, "age++;", "age++;\n            live.select(scene,age);")
    replace(probe, "encoder.queueForDestroy", "live.close();\n        encoder.queueForDestroy")
    replace(probe, "private final long buffer,", "final long buffer,")
    replace(probe, "private final ByteBuffer data;", "final ByteBuffer data;")
    install_profile()
    replace(java, """case VOLUME -> {
                        if (daylight) kernels.run(cmd, pass, sets, (width + 1) / 2, (height + 1) / 2);
                    }""", """case HALO_PROFILE, HALO_COMPOSE, VOLUME -> {
                        if (daylight && ((pass == Pass.VOLUME) == (halo.live.mode == 0)))
                            kernels.run(cmd, pass, sets, (width + 1) / 2, (height + 1) / 2);
                    }
                    case HALO_INFER -> {
                        if (daylight && halo.live.mode != 0) {
                            cmd = halo.live.infer(encoder, cmd, stack, halo.buffer, halo.staging, halo.host, halo.data);
                            // The old uniform slice was transient to the first submission.
                            var updated = encoder.transientMemory().uploadStaging(uniforms, alignment, GpuBuffer.USAGE_UNIFORM);
                            sets.get(3).pBufferInfo().get(0).buffer(((VulkanGpuBuffer)updated.buffer()).vkBuffer())
                                    .offset(updated.offset()).range(uniforms.remaining());
                        }
                    }""")


def install_profile():
    # Uncap the test session without modifying the saved graphics options.
    replace(WORK / "src/testmod/java/dev/voxel/test/Capture.java", "mc.options.pauseOnLostFocus = false;",
            "mc.options.pauseOnLostFocus = false;\n            mc.getFramerateLimitTracker().setFramerateLimit(260);")
    replace(VK / "GpuProfile.java", 'System.getProperty("voxel.scene", "game")',
            'System.getProperty("voxel.scene", "game")+"-"+System.getProperty("voxel.haloSample","current")')
    replace(VK / "Pass.java", "INTEGRATE, VOLUME,", "INTEGRATE, HALO_PROFILE, HALO_INFER, HALO_COMPOSE, VOLUME,")
    (SHADERS / "volume.comp").rename(SHADERS / "halo_compose.comp")
    shutil.copy2(HERE.parents[1] / "src/main/resources/voxel/volume.comp", SHADERS)
    # Marker for a timed queue break, never dispatched.
    (SHADERS / "halo_infer.comp").write_text("void main() {}\n")
    shader = (HERE / "halo_profile.comp").read_text(encoding="utf8")
    shader = shader[:shader.index("    planes[base]")] + """
    vec4 q = data.depth / 2000.;
    vec4 m = data.medium;
    vec4 depth = vec4(log(1.+.2*q.x), sqrt(sqrt(max(q.yzw-q.xyz,vec3(0.)))));
    vec4 medium = vec4(1.-exp(-.2*m.x), m.y, m.z, m.w);
    if (m.x<=0.) angles = vec4(0.);
    int offset = 6*(p.y*size.x+p.x);
    packedFeatures[offset] = packHalf2x16(depth.xy);
    packedFeatures[offset+1] = packHalf2x16(depth.zw);
    packedFeatures[offset+2] = packHalf2x16(medium.xy);
    packedFeatures[offset+3] = packHalf2x16(medium.zw);
    packedFeatures[offset+4] = packHalf2x16(angles.xy);
    packedFeatures[offset+5] = packHalf2x16(angles.zw);
}
"""
    (SHADERS / "halo_profile.comp").write_text("#define HALO_TRAINING\n" +
        shader.replace("vec4 planes[];", "uint packedFeatures[];"), encoding="utf8")


def run(size, scenes, span, offline):
    folder = WORK.parent / "survey"/"live"/str(size)
    folder.mkdir(parents=True, exist_ok=True)
    capture("live", scenes, folder, folder, 6*span, offline, size*8//9, size//2,
            extra=[f"-Dvoxel.haloPython={sys.executable}", f"-Dvoxel.haloWorker={Path(__file__).resolve()}",
                   f"-Dvoxel.haloSpan={span}"])
    (folder / "exchange.bin").unlink(missing_ok=True)


def report(size, scenes, span):
    import numpy as np
    folder = WORK.parent / "survey"/"live"/str(size)
    with (folder / "voxel-gpu.csv").open() as f:
        gpu = list(csv.DictReader(f))
    with (folder / "cuda.csv").open() as f:
        cuda = iter(list(csv.DictReader(f)))
    rows = []
    # Capture updates the scene after the render call. GpuProfile logs
    # that new name at frame end. The CPU interval belongs to the next
    # frame start, whereas the variant is the actual frame being drawn.
    for prev, now, nxt in zip(gpu, gpu[1:], gpu[2:]):
        camera = prev["scene"].rsplit("-", 1)[0]
        mode = now["scene"].rsplit("-", 1)[1]
        if camera == "warmup":
            continue
        entry = next(cuda) if mode != "current" else {}
        if entry.get("variant", mode) != mode or int(now["height"]) != size:
            raise ValueError(f"Out of sync: {now['frame']}")
        cost = {key: float(now[key]) for key in ("gpu_frame_ms", "volume_ms", "halo_profile_ms",
                                                  "halo_infer_ms", "halo_compose_ms")}
        cost["interval_ms"] = float(nxt["cpu_interval_ms"])
        cost["cuda_ms"] = float(entry.get("inference_ms", 0))
        cost["handoff_ms"] = cost["halo_infer_ms"]-cost["cuda_ms"] if entry else 0.
        rows.append((camera, mode, cost))
    if next(cuda, None) or len(rows) != len(scenes.split(","))*span*6:
        raise ValueError("Unexpected frame count")
    kept = []
    for key, segment in groupby(rows, lambda r:r[:2]):
        block = list(segment)
        if len(block) != span:
            raise ValueError(f"Missing frames in {key}")
        kept.extend(block[3*span//16:span-span//16])
    fields = list(kept[0][2])
    with (folder / "summary.csv").open("w", newline="") as out:
        writer = csv.writer(out)
        writer.writerow(["height","scene","variant","count","percentile",*fields])
        for name in ["all", *scenes.split(",")]:
            for mode in ("current","full","local","half"):
                values = [list(cost.values()) for cam, variant, cost in kept
                          if variant == mode and (name == "all" or name == cam)]
                for perc in (50,90):
                    result = [size,name,mode,len(values),perc,*np.percentile(values,perc,axis=0).round(4)]
                    writer.writerow(result)
                    if name == "all":
                        print(*result)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--worker", nargs=3)
    p.add_argument("--height", nargs="+", type=int, default=[720,1080])
    p.add_argument("--scenes", default=CLOUDS)
    p.add_argument("--span", type=int, default=64)
    p.add_argument("--offline", action="store_true")
    p.add_argument("--report", action="store_true", help="Summarise existing per-frame Vulkan and CUDA samples")
    args = p.parse_args()
    if args.worker:
        filename, w, h = args.worker
        with contextlib.redirect_stdout(sys.stderr):
            worker(Path(filename), int(w), int(h), sys.__stdout__.buffer)
    else:
        if not args.report:
            setup()
        for size in args.height:
            if not args.report:
                run(size, args.scenes, args.span, args.offline)
            report(size, args.scenes, args.span)
