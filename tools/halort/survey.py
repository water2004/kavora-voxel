"""Reproducible multi-weather 4096 spp survey from the isolated Minecraft client."""
import argparse
import json
import os
from pathlib import Path
import random
import shutil
import subprocess
import tempfile

from stage import ROOT, WORK, VK, prepare, replace, write_inverse

DATA = WORK.parent / "survey"
SAMPLES = 4096


def generate(split, count, seed):
    # Regions in the 512 km weather map. Keep a full cloud radius on
    # either side of each split, including the wrap and the original cameras.
    zbands = {"train": [(-200000, -27000), (28000, 87000)],
              "valid": [(139000, 153000)], "blind": [(204000, 229000)]}
    rng = random.Random(seed)
    result = []
    # Stratify separately to avoid linking time of day to weather or altitude.
    for step in range(0, count, 16):
        weather = [0.]*5 + [rng.uniform(.08, .46) for _ in range(4)] + [
            rng.uniform(.46, .85) for _ in range(5)] + [1.]*2
        times = [(23100, 23999), (0, 900), (950, 2100), (2200, 4400),
                 (4650, 6000), (6000, 7350), (7690, 9700), (9900, 11050),
                 (11050, 11950), (12000, 12800), (1100, 4300), (7800, 11300),
                 (23500, 23999), (11900, 12400), (4000, 8100), (13400, 22600)]
        heights = [(95, 480)]*7 + [(500, 1220)]*4 + [(1260, 2120)]*2 + [(2440, 4100)]*3
        rng.shuffle(weather)
        rng.shuffle(times)
        rng.shuffle(heights)
        for rain, ticks, altitude in zip(weather, times, heights):
            if len(result) >= count:
                break
            tick = rng.randint(*ticks)
            y = rng.randint(*altitude)
            aim = rng.random()
            morning = tick > 23000 or tick < 6000 or 13000 < tick < 18000
            yaw = (-90 if morning else 90) + rng.randint(-23, 23)
            if aim > .46:
                yaw += (180 if aim > .78 else rng.choice([-90, 90])) + rng.randint(-25, 25)
            if y >= 2440:
                pitch = rng.randint(10, 57)
            elif y > 1250:
                pitch = rng.randint(-26, 15)
            elif aim <= .46:
                pitch = -min(75, max(9, round(12+min(abs(tick-12000), tick, 24000-tick)*.011)))
            else:
                pitch = -rng.randint(13, 59)
            result.append(dict(name=f"{split}{len(result):04}", split=split,
                               altitude=y, yaw=(yaw+180)%360-180, pitch=pitch,
                               tick=tick, rain=round(rain, 5), seconds=rng.randint(1, 65000),
                               x=rng.randint(-250000, 250000), z=rng.randint(*rng.choice(zbands[split]))))
    return result


def install(views):
    # Keep the same local chunks resident. Only the wind-relative origin of
    # the low weather field moves to the selected sector. Time still controls
    # vertical advection and the game derives light directions from its clock.
    test = WORK / "src/testmod/java/dev/voxel/test"
    entries, params = [], []
    for v in views:
        key = v["name"].upper()
        entries.append(f"{key}(-402, {v['altitude']}, -366, {v['yaw']}, {v['pitch']}, {v['tick']}),")
        params.append(f"case {key} -> dev.voxel.HybridRenderer.INSTANCE.survey("
                      f"{v['seconds']}, {v['rain']}f, {v['x']}, {v['z']});")
    replace(test / "Scene.java", "enum Scene {", "enum Scene {\n    " + "\n    ".join(entries))
    capture = test / "Capture.java"
    replace(capture, "target = new Vec3(scene.x,scene.y,scene.z);",
            "switch (scene) {\n                " + "\n                ".join(params) +
            "\n            }\n            target = new Vec3(scene.x,scene.y,scene.z);")
    replace(capture, "!reviewed ? 60 : 24", "!reviewed ? 60 : 6")
    renderer = VK.parent / "HybridRenderer.java"
    replace(renderer, "private float sunAngle, rain,", """private float surveyRain, surveyX, surveyZ;
    public void survey(float seconds, float precipitation, float x, float z) {
        captureOffset = seconds;
        surveyRain = precipitation;
        surveyX = x;
        surveyZ = z;
    }
    private float sunAngle, rain,""")
    replace(renderer, "state.cloudColor = 0;", "rain = surveyRain;\n        state.cloudColor = 0;")
    replace(renderer, "double x = eye.x - 9.39692620786 * seconds, z = eye.z - 3.42020143326 * seconds;",
            "double x = surveyX, z = surveyZ;")


def save_spec(folder, path, spec):
    folder.mkdir(exist_ok=True, parents=True)
    encoded = json.dumps(spec, indent=2)
    dest = folder / path
    if dest.exists() and dest.read_text(encoding="utf8") != encoded:
        raise ValueError(f"Different settings for {dest}, select another directory")
    dest.write_text(encoded, encoding="utf8")


def launch(folder, views, mode, width, height, per_batch, depth, seed, offline):
    tracing = mode == "pt"
    batches = SAMPLES // per_batch
    if tracing:
        save_spec(folder, "trace.json", dict(spp=SAMPLES, batches=batches, depth=depth,
                  seed=seed, size=[1024, 1024, 96], image=[width, height]))
        save_spec(folder, "views.json", views)
        write_inverse(folder)
        views = [v for v in views if not (folder / f"{v['name']}.{width}x{height}.ptdata").is_file()]
    if not views:
        return
    prepare(mode, per_batch, depth, survey=True)
    install(views)
    game = WORK / "run"
    shots = game / "screenshots"
    if shots.exists():
        shots.rename(Path(tempfile.mkdtemp(prefix="previous-", dir=WORK.parent)) / "screenshots")
    wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    env = os.environ.copy()
    if (ROOT / ".dev/jdk-25").is_dir():
        env["JAVA_HOME"] = str(ROOT / ".dev/jdk-25")
    env["GRADLE_USER_HOME"] = str(ROOT / ".dev/gradle")
    env["TMP"] = env["TEMP"] = str(WORK.parent)
    names = ",".join(v["name"] for v in views)
    subprocess.run([str(wrapper), "-p", str(WORK), "runScenes", f"-Pscenes={names}",
                    f"-Pwidth={2*width}", f"-Pheight={2*height}", "-Dvoxel.fixedTime=0", "-Dvoxel.distance=6",
                    f"-Dvoxel.samples={batches+3 if tracing else 40}", f"-Dvoxel.haloBatches={batches}",
                    f"-Dvoxel.haloDir={folder}", f"-Dvoxel.haloSeed={seed}", f"-Dvoxel.haloMode={mode}",
                    *(["--offline"] if offline else [])], cwd=ROOT, env=env, check=True)
    shutil.copyfile(game / "voxel-gpu.csv", folder / f"{views[0]['name']}-gpu.csv")
    for v in views:
        name = v["name"]
        shutil.copyfile(shots / f"{name}.png", folder / f"{name}.png")
        if tracing and (folder / f"{name}.{width}x{height}.ptdata").stat().st_size != width*height*64:
            raise ValueError(f"Incomplete capture {name}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--folder", type=Path, default=DATA)
    parser.add_argument("--train", type=int, default=320)
    parser.add_argument("--valid", type=int, default=24)
    parser.add_argument("--blind", type=int, default=16)
    parser.add_argument("--per-batch", type=int, default=128)
    parser.add_argument("--depth", type=int, default=48)
    parser.add_argument("--offline", action="store_true")
    args = parser.parse_args()
    if args.per_batch < 64 or SAMPLES % args.per_batch:
        parser.error("Choose a multiple of 64 dividing 4096")
    views = (generate("valid", args.valid, 4027) + generate("blind", args.blind, 1201)
             + generate("train", args.train, 9630))
    launch(args.folder.resolve(), views, "pt", 256, 256, args.per_batch, args.depth, 901327, args.offline)
