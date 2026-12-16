"""Run the trained HaloRT model directly in RenderPearl via VK_NV_cooperative_matrix."""
import argparse
import csv
import shutil
from itertools import groupby
import numpy as np

from live import CLOUDS, install_profile
from nv.export import export
from stage import HERE, SHADERS, VK, WORK, capture, prepare, replace

SOURCE = HERE / "nv"
DATA = WORK.parent / "survey"


def setup(fma):
    prepare("fitted")
    install_profile()
    shutil.copy2(SOURCE / "NvDeviceMixin.java", VK.parent / "mixin")
    shutil.copy2(SOURCE / "NvNetwork.java", VK)
    replace(SHADERS.parent / "kavora-voxel.mixins.json", '"FrameMixin"', '"NvDeviceMixin", "FrameMixin"')
    passes = VK / "Pass.java"
    replace(passes, "HALO_INFER,", "NV_PREPARE, NV_CONV16, HALO_NETWORK, NV_FINISH,")
    replace(passes, "GLARE, RESOLVE;", "GLARE, RESOLVE, NV_CONV32, NV_CONV48, NV_CONV64, NV_TRANSFORM, NV_ATTENTION;")
    replace(passes, "static final Pass[] ORDER = values();", """static final Pass[] ORDER = values();
    static final Pass[] FRAME = java.util.Arrays.copyOf(ORDER, RESOLVE.ordinal()+1);""")
    replace(passes, 'append(out, directory, "frame.glsl");',
            'if (!name.startsWith("nv_")) append(out, directory, "frame.glsl");')
    gpu = VK / "GpuProfile.java"
    java = VK / "HybridCompute.java"
    for file in (gpu, java):
        file.write_text(file.read_text(encoding="utf8").replace("Pass.ORDER", "Pass.FRAME"), encoding="utf8")
    (SHADERS / "halo_infer.comp").rename(SHADERS / "halo_network.comp")
    replace(SHADERS / "halo_compose.comp", "return halo[q.y*size.x+q.x];",
            "return halo[6*size.x*size.y+q.y*size.x+q.x];")
    shutil.copy2(SOURCE / "tensors.glsl", SHADERS)
    for op in ("prepare","finish","transform","attention"):
        shutil.copy2(SOURCE / (op+".comp"), SHADERS / ("nv_"+op+".comp"))
    variant = "#define USE_FMA\n" if fma else ""
    for oc in (16,32,48,64):
        (SHADERS / f"nv_conv{oc}.comp").write_text(f"#define CHANNELS {oc}\n" + variant +
            (SOURCE / "conv.comp").read_text(encoding="utf8"), encoding="utf8")
    kernels = VK / "ComputeKernels.java"
    # The client's SPIRV-Cross build rejects OpTypeCooperativeMatrixNV.
    # Every convolution declares exactly one SSBO, plus the push constants.
    replace(kernels, "resources[i] = reflect(s, code);",
            """resources[i] = pass.name.startsWith("nv_conv")
                    ? new Binding[]{new Binding(101, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)} : reflect(s, code);""")
    replace(kernels, "check(vkCreatePipelineLayout(device, layout, null, result),",
            """if (pass.name.startsWith("nv_")) layout.pPushConstantRanges(
                VkPushConstantRange.calloc(1,s).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT).size(64));
            check(vkCreatePipelineLayout(device, layout, null, result),""")
    replace(kernels, "void destroy() {", """void constants(VkCommandBuffer cmd, Pass pass, java.nio.IntBuffer args) {
        vkCmdPushConstants(cmd,layouts[pass.ordinal()],VK_SHADER_STAGE_COMPUTE_BIT,0,args);
    }

    void destroy() {""")
    probe = VK / "HaloProbe.java"
    replace(probe, 'case "capture" -> 32;', 'case "nv" -> 28;')
    replace(probe, "private String scene =", "String scene =")
    replace(probe, "private int age;", "int age;")
    replace(probe, 'if (replay || scene.equals("warmup") || age != (tracing ? batches : 4)) return;',
            """int span = Integer.getInteger("voxel.haloSpan");
        if (!Boolean.getBoolean("voxel.nvDump") || scene.equals("warmup") ||
            age%span!=3 || age>4*span) return;""")
    replace(probe, 'pending = path(tracing ? ".ptdata" : mode.equals("renderer") ? ".pairs" : ".features");',
            'pending = path("."+System.getProperty("voxel.haloSample")+".nvdata");')
    replace(java, "private HaloProbe halo;", "private HaloProbe halo;\n    private NvNetwork nv;")
    replace(java, "halo = new HaloProbe(device,s,w,h);",
            "halo = new HaloProbe(device,s,w,h);\n        nv = new NvNetwork(device,cmd,s,w,h);")
    replace(java, "halo.begin(cmd,stack);", "halo.begin(cmd,stack);\n            nv.begin(cmd,stack,halo.scene,halo.age);")
    replace(java, "edge.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT);",
            "edge.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);")
    replace(java, "kernels.descriptors(s,101);", "kernels.descriptors(s,102);\n        nv.bind(sets.get(101),s);")
    replace(java, "halo = null;", "halo = null;\n        if(nv!=null) nv.release(encoder);\n        nv=null;")
    replace(java, """case VOLUME -> {
                        if (daylight) kernels.run(cmd, pass, sets, (width + 1) / 2, (height + 1) / 2);
                    }""", """case HALO_PROFILE, HALO_COMPOSE, VOLUME -> {
                        if (daylight && ((pass == Pass.VOLUME) == (nv.mode == 0)))
                            kernels.run(cmd, pass, sets, (width + 1) / 2, (height + 1) / 2);
                    }
                    case NV_PREPARE, NV_CONV16, HALO_NETWORK, NV_FINISH -> {
                        if (daylight && nv.mode != 0) {
                            nv.run(cmd, stack, kernels, sets, pass);
                            if (pass == Pass.NV_FINISH) halo.capture(cmd,stack);
                        }
                    }""")


def run(height, args):
    folder = args.output / str(height)
    folder.mkdir(parents=True, exist_ok=True)
    w,h = height*8//9, height//2
    export(DATA / "angular/weights.pt", folder / "graph.bin", w, h)
    capture("nv", args.scenes, folder, folder, 6*args.span, args.offline, w, h,
            extra=[f"-Dvoxel.haloSpan={args.span}",f"-Dvoxel.nvDump={str(args.dump).lower()}",
                   f"-Dvoxel.haloFma={str(args.fma).lower()}"])


def report(height, args):
    folder = args.output / str(height)
    with (folder / "voxel-gpu.csv").open() as f:
        gpu = list(csv.DictReader(f))
    rows = []
    for prev, now, nxt in zip(gpu, gpu[1:], gpu[2:]):
        scene = prev["scene"].rsplit("-", 1)[0]
        if scene == "warmup":
            continue
        mode = now["scene"].rsplit("-", 1)[1]
        if int(now["height"]) != height:
            raise ValueError(f"Unexpected render height on frame {now['frame']}")
        costs = {k:float(now[k]) for k in ("gpu_frame_ms", "volume_ms", "halo_profile_ms", "nv_prepare_ms",
                    "nv_conv16_ms", "halo_network_ms", "nv_finish_ms", "halo_compose_ms")}
        costs["network_ms"] = sum(costs[k] for k in ("nv_prepare_ms","nv_conv16_ms","halo_network_ms","nv_finish_ms"))
        costs["cloud_ms"] = (costs["volume_ms"] if mode=="current" else
                             costs["halo_profile_ms"]+costs["network_ms"]+costs["halo_compose_ms"])
        costs["cpu_record_ms"] = float(now["cpu_record_ms"])
        costs["interval_ms"] = float(nxt["cpu_interval_ms"])
        rows.append((scene, mode, costs))
    if len(rows) != len(args.scenes.split(","))*args.span*6:
        raise ValueError("Unexpected frame count")
    kept = []
    for key, group in groupby(rows, lambda r:r[:2]):
        segment = list(group)
        if len(segment) != args.span:
            raise ValueError(f"Unexpected block size for {key}")
        kept.extend(segment[3*args.span//16:args.span-args.span//16])
    with (folder / "summary.csv").open("w", newline="") as out:
        writer = csv.writer(out)
        writer.writerow(["height","scene","variant","count","percentile",*kept[0][2]])
        for name in ["all", *args.scenes.split(",")]:
            for mode in ("current","full","local","half"):
                block = [list(costs.values()) for scene,variant,costs in kept
                         if mode==variant and (scene==name or name=="all")]
                for perc in (50,90):
                    row = [height,name,mode,len(block),perc,*np.percentile(block,perc,axis=0).round(4)]
                    writer.writerow(row)
                    if name=="all" and perc==50:
                        print(*row)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--height", nargs="+", type=int, default=[720,1080])
    p.add_argument("--scenes", default=CLOUDS)
    p.add_argument("--span", type=int, default=64)
    p.add_argument("--offline", action="store_true")
    p.add_argument("--dump", action="store_true")
    p.add_argument("--fma", action="store_true", help="Use ordinary FP32 multiply-adds for the convolution control run")
    p.add_argument("--report", action="store_true")
    args = p.parse_args()
    args.output = DATA / ("fma" if args.fma else "nv")
    if args.dump:
        args.output /= "validation"
    if args.span < 16 or any(h<=0 or h%36 for h in args.height):
        p.error("Use at least 16 frames per block and 16:9 sizes divisible by 4 for half-scale inference")
    if not args.report:
        setup(args.fma)
    for size in args.height:
        if not args.report:
            run(size, args)
        report(size, args)
        if args.dump:
            from nv.check import verify
            verify(args.output / str(size), args.scenes.split(","), size*8//9, size//2)
