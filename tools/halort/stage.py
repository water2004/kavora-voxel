"""Prepare the isolated test client. The normal mod and shader bundle stay untouched."""
import argparse
import json
import os
import re
from pathlib import Path
import shutil
import subprocess
from phase import write_inverse

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
WORK = ROOT / ".dev" / "halo" / "project"
VK = WORK / "src/main/java/dev/kavora/shaders/vk"
PACK = WORK / "packs/kavora-voxel"
GRAPH = PACK / "graph"
SHADERS = PACK / "programs"
SHARED = WORK / "src/shaderShared/java/dev/kavora/shaders/vk"
CAMERAS = ("cloud_rim,cloud_face,cloud_noon,cloud_bands,cloud_west,clouddawn,cloud_top,cloud_rain,"
           "cloud_sea,cloud_above,highnoon,cloud_over,pines,dusk,cloud_deck,clouddusk")
VERIFICATION = "cloud_rim,cloud_noon,cloud_rain,clouddawn"
DEEPER = "cloud_rim,cloud_noon,cloud_rain,cloud_face,cloud_above"


def replace(path, before, after):
    src = path.read_text(encoding="utf8")
    if src.count(before) != 1:
        raise RuntimeError(f"Review the HaloRT hook for {path.name} near {before!r}")
    path.write_text(src.replace(before, after), encoding="utf8")


def training_views():
    # Disjoint positions from the screenshot list. Cover forward, side and
    # back lighting at different heights on one level, in both kinds of weather.
    views = []
    for x, z in ((1374, -887), (-2056, -2170), (2561, 1640), (89, 2779)):
        for altitude, pitch in ((135, -28), (1150, -12), (2840, 24)):
            for yaw in (-88, 36, 98):
                i = len(views)
                tick = (630, 2100, 5270, 8790, 11180, 11930, 9970)[(5*i) % 7]
                views.append(f"FIT{i}({x}, {altitude}, {z}, {yaw}, {pitch}, {tick}),")
    # Include low and negative solar elevations and a range of daylight
    # directions under overcast skies. Keep this set away from the test views.
    for x, z in ((-905, -2422), (1982, 703), (981, 2605), (-3668, 408)):
        for j, yaw in enumerate((-95, 96, -63, 110, 69, -108)):
            i = len(views)
            tick = ((23800, 12350, 23400, 12750, 12950, 23100) if i < 48
                    else (1320, 2680, 5140, 7640, 9360, 11100))[j]
            views.append(f"FIT{i}({x}, {162 + 319*(j%4)}, {z}, {yaw}, {-16-8*(i%5)}, {tick}),")
    return views


def prepare(mode, spp=32, depth=48, survey=False, stripes=1):
    if (WORK / "src").resolve() != ROOT / ".dev/halo/project/src":
        raise RuntimeError("Refusing to overwrite redirected experiment sources")
    WORK.mkdir(parents=True, exist_ok=True)
    for name in ("gradle.properties", "settings.gradle", "build.gradle"):
        shutil.copy2(ROOT / name, WORK)
    # Replace only our generated sources. Never copy a game instance or a user config.
    if (WORK / "src").exists():
        shutil.rmtree(WORK / "src")
    shutil.copytree(ROOT / "src", WORK / "src")
    if PACK.resolve() != ROOT / ".dev/halo/project/packs/kavora-voxel":
        raise RuntimeError("Refusing to overwrite redirected pack")
    if PACK.exists():
        shutil.rmtree(PACK)
    shutil.copytree(ROOT / "packs/kavora-voxel", PACK)
    if mode == "baseline":
        return
    java = VK / "GraphExecutor.java"
    # Allocate after the shipped frame bindings. Live shadows and held lights
    # keep their own slots even while the offline probe is recording.
    first = 1 + max(int(slot) for path in SHADERS.rglob("*")
                    if path.suffix in (".comp", ".glsl", ".vert", ".frag")
                    for slot in re.findall(r"\bbinding\s*=\s*(\d+)", path.read_text(encoding="utf8")))
    slots = {name: first + i for i, name in enumerate(("BUFFER", "FIELD", "VOLUME", "PHASE"))}
    with (SHADERS / "frame.glsl").open("a", encoding="utf8") as frame:
        for name, slot in slots.items():
            frame.write(f"\n#define HALO_{name} {slot}\n")
    # Only the generated test client owns readback and reference uniforms.
    # Dispatch, order and all intermediate images use normal graph declarations.
    resources = json.loads((GRAPH/"resources.json").read_text())
    resources["batch"]["when"] = "0"
    frame = json.loads((GRAPH/"frame.json").read_text())
    frame["variables"].update(cw="ceil(w/2)", ch="ceil(h/2)")
    frame["state"].update(probeFirst="0", probeActive="0", surveyX="0", surveyZ="0")
    (GRAPH/"frame.json").write_text(json.dumps(frame, indent=2))
    inputs = {"probeData": slots["BUFFER"]}
    if mode == "pt":
        inputs["probePhase"] = slots["PHASE"]
        resources["images"].append(dict(binding=slots["FIELD"], sampled=slots["VOLUME"],
                                       format="r16f", size=["1024", "1024", "96"]))
    resources["inputs"].update(inputs)
    (GRAPH/"resources.json").write_text(json.dumps(resources, indent=2))
    replace(SHARED/"PackSpec.java", "enum Input {", "enum Input {\n        " + ", ".join(inputs) + ",")
    replace(SHARED/"PackSpec.java", "case voxels, distant,", "case " + ", ".join(inputs) + ", voxels, distant,")
    shutil.copy2(HERE / "HaloProbe.java", VK)
    replace(java, "private GpuProfile profile;", "private GpuProfile profile;\n    private HaloProbe halo;")
    replace(java, "int bytes=copyWorld(cmd,stack);", """if (fresh || halo==null) {
                if (halo!=null) halo.release(encoder);
                halo=new HaloProbe(device,stack,target.width,target.height);
            }
            halo.begin(cmd,stack);
            plan.vars.set("probeFirst",halo.first());
            plan.vars.set("probeActive",halo.active());
            int bytes=copyWorld(cmd,stack);""")
    replace(java, "case color ->", "case probeData -> halo.bind(slot,s);\n                " +
            ("case probePhase -> halo.bindPhase(slot,s);\n                " if mode=="pt" else "") + "case color ->")
    replace(java, "resources.close();", "if (halo!=null) halo.release(encoder);\n        resources.close();")
    def probes(*items):
        path = GRAPH/"passes.json"
        passes = json.loads(path.read_text())
        i = next(i for i, p in enumerate(passes) if p["name"] == "volume")
        passes[i:i] = [dict(name=k, shader=k+".comp", when=when, groups=groups) for k,when,groups in items]
        path.write_text(json.dumps(passes,indent=2))
        replace(java,"op.completed();",f'if (pass.name.equals("{items[-1][0]}")) halo.capture(cmd,stack);\n                op.completed();')
    if mode in ("capture", "renderer", "pt"):
        shutil.copy2(HERE / "halo_profile.comp", SHADERS)
        shutil.copy2(HERE / "capture_ray.glsl", SHADERS)
        if mode in ("renderer", "pt") and not survey:
            scenes = WORK / "src/testmod/java/dev/kavora/shaders/test/Scene.java"
            replace(scenes, "enum Scene {", "enum Scene {\n    " + "\n    ".join(training_views()))
            wet = ", ".join(f"FIT{i}" for i in [33, 34, 35, *range(48, 60)])
            replace(scenes, "case PUDDLES, COBBLES, FOIL, PAVEMENT, BOARDS,",
                    f"case {wet}, PUDDLES, COBBLES, FOIL, PAVEMENT, BOARDS,")
        if mode in ("renderer", "pt"):
            replace(SHADERS / "halo_profile.comp", '#include "sky.glsl"',
                    '#define HALO_TRAINING\n#include "sky.glsl"')
        if mode == "renderer":
            replace(SHADERS / "cloud_ray.glsl", "accum += dtau;\n                if (accum > 20.)",
                    """float sun = cloudBeamDepth(p,rho,light,threshold,footprint);
                float phase = phaseLookup(c,false,true);
                float firstOrder = phase*exp(-sun);
                float higher = twoStream(column,sun,phase,ray.y,false).x-firstOrder;
                float weight = exp(-accum)*(1.-exp(-dtau));
                target += weight*vec4(higher,firstOrder,1.,t);
                accum += dtau;
                if (accum > 20.)""")
            replace(SHADERS / "volume/cloud_features.comp", '#include "cloud_ray.glsl"',
                    'vec4 target;\n#include "cloud_ray.glsl"')
        if mode == "pt":
            shutil.copy2(HERE / "pt_field.comp", SHADERS)
            src = (HERE / "pt_trace.comp").read_text(encoding="utf8")
            if survey:
                src = f"#define PT_GROUP\n#define PT_STRIPES {stripes}\n" + src
            (SHADERS / "pt_trace.comp").write_text(
                f"#define PT_SPP {spp}\n#define PT_DEPTH {depth}\n" + src, encoding="utf8")
            groups = ["w/2", f"ceil(h/2)/{stripes}"] if survey else ["w/16", "h/16"]
            probes(("pt_field", "daylight&&probeFirst", ["128","128","96"]),
                   ("halo_profile", "daylight&&probeFirst", ["w/16","h/16"]),
                   ("pt_trace", "daylight&&probeActive", groups))
            return
        probes(("halo_profile", "daylight", ["w/16","h/16"]))
        return

    replace(SHADERS / "volume/volume.comp", '#include "sky.glsl"',
            (HERE / "replay.glsl").read_text(encoding="utf8") + '\n#include "sky.glsl"')
    if mode in ("replay", "fitted", "reference"):
        replace(SHADERS / "sky.glsl", "float tau = cloudBeamDepth(p,rho,lightDir,threshold,footprint);",
                """#ifdef HALO_REPLAY
        float tau = 0.;
#else
        float tau = cloudBeamDepth(p,rho,lightDir,threshold,footprint);
#endif""")
    first_order = "phase*exp(-tau)+" if mode == "multi" else ""
    replace(SHADERS / "sky.glsl", "vec2 source=twoStream(column,tau,phase,d.y,false);",
            f"""vec2 source=twoStream(column,tau,phase,d.y,false);
#ifdef HALO_REPLAY
        source.x={first_order}haloResponse();
#endif""")


def run(mode, verification=False, offline=False, deeper=False):
    scenes = CAMERAS
    if deeper:
        scenes = DEEPER
    elif verification:
        scenes = VERIFICATION
    elif mode == "pt":
        scenes = ",".join(f"fit{i}" for i in range(len(training_views()))) + "," + scenes
    traced = "depth128" if deeper else "verification" if verification else "paths"
    folders = {"capture": "frames", "renderer": "pairs", "replay": "direct", "pt": traced}
    folder = WORK.parent / folders.get(mode, mode)
    folder.mkdir(exist_ok=True)
    samples = 40
    extra = []
    if mode == "pt":
        batches, seed = (128, 33007) if verification else (16, 11867)
        if deeper:
            batches = 64
        write_inverse(folder)
        spec = dict(spp=batches*(8 if deeper else 32), batches=batches,
                    depth=128 if deeper else 48, seed=seed, size=[1024,1024,96])
        (folder / "trace.json").write_text(json.dumps(spec, indent=2), encoding="utf8")
        samples = batches+3
        extra.extend([f"-Dvoxel.haloBatches={batches}", f"-Dvoxel.haloSeed={seed}"])
    out = ROOT / "evidence" / "halort" / (traced if mode == "pt" else mode)
    capture(mode, scenes, folder, out, samples, offline, extra=extra)


def capture(mode, scenes, folder, out, samples, offline, width=640, height=360, fixed=125,
            extra=(), profile="voxel-gpu.csv"):
    game = WORK / "run"
    extra = list(extra)
    if offline:
        extra.append("--offline")
    wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    env = os.environ.copy()
    if (ROOT / ".dev/jdk-25").is_dir():
        env["JAVA_HOME"] = str(ROOT / ".dev/jdk-25")
    env["GRADLE_USER_HOME"] = str(ROOT / ".dev/gradle")
    env["TMP"] = env["TEMP"] = str(WORK.parent)
    shots = game / "screenshots"
    # Preserve previous results. This directory belongs solely to the generated client.
    if shots.exists():
        import tempfile
        previous = Path(tempfile.mkdtemp(prefix="previous-", dir=WORK.parent))
        shots.rename(previous / "screenshots")
    subprocess.run([str(wrapper), "-p", str(WORK), "runScenes", "-PbuiltPack", f"-Pscenes={scenes}",
                    f"-Pwidth={2*width}", f"-Pheight={2*height}", f"-Dvoxel.fixedTime={fixed}", "-Dvoxel.distance=6",
                    *extra, f"-Dvoxel.samples={samples}",
                    f"-Dvoxel.haloDir={folder}", f"-Dvoxel.haloMode={'replay' if mode == 'reference' else mode}"],
                   cwd=ROOT, env=env, check=True)
    out.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(game / "voxel-gpu.csv", out / profile)
    for name in scenes.split(","):
        if name.startswith("fit"):
            continue
        shutil.copyfile(shots / f"{name}.png", out / f"{name}.png")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["baseline", "capture", "renderer", "replay", "fitted", "multi", "reference", "pt"])
    parser.add_argument("--run", action="store_true", help="Also launch the isolated Fabric scene capture")
    checks = parser.add_mutually_exclusive_group()
    checks.add_argument("--verify", action="store_true", help="PT only, four independent 4096 spp captures")
    checks.add_argument("--deeper", action="store_true", help="PT only, five 128-collision captures")
    parser.add_argument("--offline", action="store_true", help="Use existing Gradle artifacts")
    args = parser.parse_args()
    if (args.verify or args.deeper) and args.mode != "pt":
        parser.error("--verify and --deeper require pt")
    prepare(args.mode, 8 if args.deeper else 32, 128 if args.deeper else 48)
    if args.run:
        run(args.mode, args.verify, args.offline, args.deeper)
