"""Build a local comparison from untouched runScenes PNGs and independent Vulkan traces.

Usage: python tools/clouds/report.py <directory>/study.json
All paths in the manifest are relative to its folder. See comparison.md.
Only PNG headers and end markers are read. The viewer opens the originals.
"""
import argparse
import csv
import hashlib
import json
import math
import os
import re
import statistics
import struct
from collections import defaultdict
from pathlib import Path

# Charge the entire shared sky-view and reflection map to clouds. A final
# water pass can also contain the front-layer blend. Report it separately
# and provide a second bound including *all* water work without overlap.
GROUPS = {
    "sky": ["skyview"],
    "weather": ["cloud_noise", "cloud_spectrum", "cloud_weather", "cloud_climate"],
    "volume": ["cloud_profile", "cloud_voxels", "cloud_develop", "cloud_distant", "cloud_horizon"],
    "distance": ["cloud_distance_y", "cloud_distance_x", "cloud_distance_z"],
    "light": ["cloud_light"],
    "shadow": ["cloud_ground", "cloud_shadow", "cloud_rows", "cloud_columns"],
    "environment": ["map_features", "map_scatter", "map_compose", "environment"],
    "trace": ["cloud_features", "cloud_scatter", "cloud_compose", "volume", "cloud_trace"],
    "resolve": ["cloud_reconstruct", "cloud_composite"],
}
MEMORY = {"driver": "driver_local_usage_bytes", "allocated": "vma_local_allocated_bytes",
          "reserved": "vma_local_reserved_bytes", "renderer": "hybrid_bytes"}
SHARED = ("water", "water_screen", "horizon", "froxel", "integrate", "temporal", "frame_generation")
AGGREGATES = ("static", "motion", "reference")
LABELS = ("median", "p95", "mean", "max")


def quantile(values, q):
    v = sorted(values)
    fraction, i = math.modf(q * (len(v) - 1))
    i = int(i)
    return v[i] + (v[min(i + 1, len(v)-1)] - v[i]) * fraction


def summarize(rows):
    result = {"n": len(rows)}
    for key in rows[0]:
        # Driver memory is polled on retirement every 32 frame IDs.
        # Never treat the 31 carried-forward rows as fresh observations.
        values = [r[key] for r in rows if r[key] is not None]
        if key in MEMORY and (not values or min(values) < 0):
            # Missing VK_EXT_memory_budget must not look like a measurement.
            result[key] = [None] * len(LABELS)
            continue
        result[key] = [round(value, 5) for value in (
            statistics.median(values), quantile(values, .95), statistics.mean(values), max(values))]
    return result


def relative(path, root):
    return Path(os.path.relpath(path, root)).as_posix()


def read_json(file):
    return json.loads(file.read_text(encoding="utf-8-sig"))


def read_run(directory, profile, root):
    """Audit each source directory. Reject capture traces masquerading as benchmarks."""
    path = directory / "run.json"
    run = read_json(path) if path.exists() else {}
    log = next((directory / s for s in ("console.log", "latest.log") if (directory / s).is_file()), None)
    text = log.read_text(encoding="utf-8-sig", errors="replace") if log else ""
    evidence = []
    if "profile" in run:
        if run["profile"] is not profile:
            raise ValueError(f"Expected profile={profile} in {path}")
        evidence.append("run.json")
    for flag in set(re.findall(r"Cloud study [^\n]*readback (true|false)", text)):
        if (flag == "true") == profile:
            raise ValueError(f"Conflicting readback flag in {log}")
        evidence.append("readback " + flag)
    options = directory / "options.txt"
    if options.exists():
        opts = dict(line.split(":", 1) for line in options.read_text(encoding="utf-8-sig").splitlines()
                    if ":" in line)
        if opts.get("enableVsync", "false") != "false":
            raise ValueError(f"VSync enabled in {options}")
        if "enableVsync" in opts:
            evidence.append("enableVsync=false")
    if profile:
        if not ("run.json" in evidence or "readback false" in evidence):
            raise ValueError(f"Need profile=true in run.json or readback false in logs for {directory}")
        if "Saved screenshot as" in text or any((directory / "png").glob("*.png")):
            raise ValueError(f"Unexpected screenshot readback in timing run {directory}")
    video = directory / "kavora-voxel.json"
    config = None
    if video.exists():
        config = read_json(video)
        if config.get("frame_generation", 0):
            raise ValueError(f"Frame generation enabled in {video}")
        if config.get("upscaler", 0):
            raise ValueError(f"Internal scale would differ from the output in {video}")
        evidence.append("frame_generation=0, upscaler=0")
    if "Presented interpolated + real frame" in text:
        raise ValueError(f"Frame generation active in {log}")
    args = directory / "launch.args"
    if args.exists():
        flags = dict(re.findall(r'^"?-Dvoxel\.([^=\r\n]+)=([^"\r\n]*)',
                               args.read_text(encoding="utf-8-sig"), re.M))
        if "profileMotion" in flags and flags["profileMotion"].lower() != str(profile).lower():
            raise ValueError(f"Contradictory profileMotion in {args}")
        if flags.get("settle", "1") != "1":
            raise ValueError(f"Non-unit frame settling in {args}")
    terrain = directory / "tectonic.json"
    terrain_hash = hashlib.sha256(terrain.read_bytes()).hexdigest() if terrain.exists() else None
    devices = re.findall(r"Using graphics device: (.+)", text)
    drivers = re.findall(r"Using graphics backend Vulkan, using drivers: (.+)", text)
    cameras = {}
    for name, pos, yaw, pitch, fov, mode in re.findall(
            r"Cloud study (\w+) at \((.+?)\), yaw (.+?), pitch (.+?), FOV (.+?), mode (\d+)", text):
        if name in cameras or int(mode) != run.get("mode", int(mode)):
            raise ValueError(f"Repeated scene or mismatched mode for {name} in {log}")
        cameras[name] = {"position": list(map(float, pos.split(","))), "yaw": float(yaw),
                         "pitch": float(pitch), "fov": round(float(fov), 3)}
    for name, ticks, rain in re.findall(r"Sampling voxel scene (\w+) at (\d+) ticks, rain ([\d.]+)", text):
        if name in cameras:
            cameras[name].update(ticks=int(ticks), rain=round(float(rain), 1))
    clocks = {name: float(value) for name, value in re.findall(r"Cloud clock (\w+) ([\d.+Ee-]+) s", text)}
    for name, camera in cameras.items():
        camera["wind_s"] = clocks.get(name, run.get("time"))
    for name, count, box, angle, brightness, rain, thunder in re.findall(
            r"Cloud conditions (\w+) (\d+) sky (.+?) angle (.+?) rad, brightness (.+?), rain (.+?), thunder ([^\s]+)", text):
        if name in cameras and int(count) == run.get("samples"):
            cameras[name]["sky"] = [box, round(float(angle), 5), round(float(brightness), 2),
                                    round(float(rain), 2), round(float(thunder), 2)]
    return {"directory": relative(directory, root), "timing": profile, "run": run,
            "video": config, "terrain": terrain_hash,
            "evidence": evidence, "cameras": cameras, "gpu": devices[-1] if devices else None,
            "driver": drivers[-1] if drivers else None}


def read_times(row, groups, source):
    def ms(key):
        t = float(row[key + "_ms"])
        if not math.isfinite(t) or t < 0:
            raise ValueError(f"{source} frame {row['frame']}: invalid {key} time")
        return t

    times = {g: sum(ms(stage) for stage in stages) for g, stages in groups.items()}
    times["cloud"] = sum(times.values())
    times["gpu"] = ms("gpu_frame")
    times["update"] = times["volume"] + times["distance"]
    times["field_updates"] = times["weather"] + times["update"] + times["light"]
    for key in SHARED:
        times[key] = ms(key)
    times["cloud_with_water"] = times["cloud"] + times["water"] + times["water_screen"]
    for key, column in MEMORY.items():
        value = int(row[column])
        times[key] = value / 1048576 if value >= 0 else -1
    if times["gpu"] <= 0 or times["cloud_with_water"] > times["gpu"] + .005:
        raise ValueError(f"Bad timestamps in {source} at frame {row['frame']}")
    return times


def parse_profile(path, warm, expected, scenes, audit):
    samples = defaultdict(list)
    frames = defaultdict(list)
    with path.open(encoding="utf-8-sig", newline="") as stream:
        reader = csv.DictReader(stream)
        header = reader.fieldnames or []
        fields = set(header)
        if len(fields) != len(header):
            raise ValueError(f"Duplicate columns in {path}")
        intervals = []
        if "before_ms" in fields or "after_ms" in fields:
            intervals = header[header.index("before_ms"):header.index("after_ms")+1]
            if not intervals or not all(k.endswith("_ms") for k in intervals):
                raise ValueError(f"Invalid Vulkan timestamp range in {path}")
            audit.update(intervals=intervals, worst_residual_ms=0.0, driver_polls={})
        last_usage = -1
        if "environment_ms" not in fields or not {"volume_ms", "cloud_trace_ms"} & fields:
            raise ValueError(f"Expected per-pass Vulkan timestamps in {path}")
        groups = {k: [s for s in v if s + "_ms" in fields] for k, v in GROUPS.items()}
        unknown = {f for f in fields if f.startswith(("cloud_", "map_")) and f.endswith("_ms")}
        unknown -= {s + "_ms" for group in groups.values() for s in group}
        if unknown:
            raise ValueError(f"Unaccounted cloud stages {unknown}")
        audit.update(groups=groups, ranges={})
        for row in reader:
            frame = int(row["frame"])
            poll = last_usage < 0 or frame % 32 == 0
            last_usage = int(row[MEMORY["driver"]])
            name = row["scene"]
            if name.removesuffix("_motion") not in scenes:
                continue
            if [int(row["width"]), int(row["height"])] != expected:
                raise ValueError(f"Resolution changed within {path} at frame {row['frame']}")
            if row["isolated"] != audit.setdefault("isolated", row["isolated"]):
                raise ValueError(f"Mixed isolation settings in {path}")
            times = read_times(row, groups, path)
            if intervals:
                marks = [float(row[k]) for k in intervals]
                gap = abs(math.fsum(marks) - times["gpu"])
                # Adjacent intervals and whole-frame duration are independently
                # rounded to .0001 ms in GpuProfile.millis().
                if (not all(math.isfinite(v) and v >= 0 for v in marks)
                        or gap > (len(marks) + 1) * .00005 + 1e-9):
                    raise ValueError(f"Inconsistent Vulkan timestamps in {path} at frame {frame}")
                audit["worst_residual_ms"] = max(audit["worst_residual_ms"], round(gap, 7))
                if last_usage >= 0 and not poll:
                    times["driver"] = None
            if "executed_passes" in fields:
                extents = [int(row[k]) for k in ("trace_w", "trace_h", "layer_w", "layer_h")]
                if extents != audit.setdefault("extents", extents):
                    raise ValueError(f"Cloud dimensions changed in {path} at frame {frame}")
                if "volume_ms" in fields and "mode" in audit["run"]:
                    if int(row["matrix_batch"]) != audit["run"]["mode"]:
                        raise ValueError(f"Unexpected matrix path in {path} at frame {frame}")
            frames[name].append(frame)
            samples[name].append(times)

    run = audit["run"]
    if not samples:
        raise ValueError(f"No matching scenes in {path}")
    for name, rows in samples.items():
        scene = name.removesuffix("_motion")
        duration = scenes[scene].get("frames", 1)
        ids = frames[name]
        motion = name.endswith("_motion")
        # Motion follows a full, separately tagged stationary run. Keep the
        # whole trajectory, including entering strips and weather changes.
        skip = 0 if motion else warm
        count = duration if motion else run.get("samples", len(rows))
        if len(rows) != count or len(rows) <= skip or ids != list(range(ids[0], ids[0] + count)):
            raise ValueError(f"{path} {name}: expected {count} contiguous frames, saw {len(rows)} "
                             f"in {ids[0]}..{ids[-1]} with warmup {skip}")
        if motion and (duration == 1 or not frames.get(scene) or ids[0] != frames[scene][-1] + 1):
            raise ValueError(f"Motion did not immediately follow stationary warmup in {path} / {scene}")
        if not motion and duration > 1 and name + "_motion" not in samples:
            raise ValueError(f"No motion profile for {scene} in {path}")
        audit["ranges"][name] = dict(first=ids[0], skipped=skip, start=ids[skip], last=ids[-1],
                                     count=count - skip)
        if intervals:
            audit["driver_polls"][name] = [i for i, row in zip(ids[skip:], rows[skip:])
                                           if row["driver"] is not None and row["driver"] >= 0]
        yield name, rows[skip:]


def image_header(path):
    with path.open("rb") as stream:
        h = stream.read(24)
        if len(h) != 24 or h[:8] != b"\x89PNG\r\n\x1a\n" or h[12:16] != b"IHDR":
            raise ValueError(f"Not a PNG: {path}")
        stream.seek(-12, 2)
        if stream.read() != b"\0\0\0\0IEND\xaeB\x60\x82":
            raise ValueError(f"Truncated PNG: {path}")
    return list(struct.unpack(">II", h[16:]))


def frames(directory, name, output, root):
    still = directory / (name + ".png")
    images = sorted(directory.glob(name + "-[0-9]*.png"))
    if images and still.exists():
        raise ValueError(f"Ambiguous sequence and still: {still}")
    if not images:
        images = [still] if still.exists() else []
    for i, image in enumerate(images):
        if image != still and image.name != f"{name}-{i:03d}.png":
            raise ValueError(f"Discontinuous sequence at {image}")
        if image_header(image) != output:
            raise ValueError(f"Unexpected PNG dimensions: {image}")
    return [relative(p, root) for p in images]


def timeline(runs):
    # Use integer timestamp ticks in the HTML. For repeated trajectories
    # compare the same pose across runs, never unrelated adjacent frames.
    return {key: [round(statistics.median(row[key] for row in pose) * 10000)
                  for pose in zip(*runs, strict=True)] for key in ("cloud", "gpu")}


def summary_row(variant, output, key, metrics):
    row = {"id": variant["id"], "scene": key, "samples": metrics["n"],
           "output": " × ".join(map(str, output)), "rays": variant["rays"]}
    for field, values in metrics.items():
        if field == "n":
            continue
        unit = "MiB" if field in MEMORY else "ms"
        for label, value in zip(LABELS, values):
            row[f"{field}_{unit}_{label}"] = value
    return row


def check_sources(info, sources):
    # An exposure, pose or driver mismatch can make equally named scenes
    # incomparable, even when both PNGs have the correct dimensions.
    shared, renderers, cameras, conditions = {}, {}, {}, {}
    for source in sources:
        run = source["run"]
        directory = source["directory"]
        values = {k: source.get(k) for k in ("gpu", "driver", "isolated")}
        values.update({k: run.get(k) for k in ("width", "height")})
        for key, size in zip(("width", "height"), info["output"]):
            if values[key] is not None and values[key] != size:
                raise ValueError(f"{directory} {key} does not match study output")
        for k, value in values.items():
            if value is not None and value != shared.setdefault(k, value):
                raise ValueError(f"{directory} {k}={value} differs from {shared[k]}")
        version = source["variant"]
        render = renderers.setdefault(version, {})
        for k in ("mode", "full", "build"):
            if k in run and run[k] != render.setdefault(k, run[k]):
                raise ValueError(f"{directory} {k} disagrees within {version}")
        for name in source["scenes"]:
            if source["cameras"] and name not in source["cameras"]:
                raise ValueError(f"{directory} is missing camera data for {name}")
            # Alpine and lowland scenes can intentionally occupy different
            # worlds, wind clocks and terrain budgets. Match by scene.
            camera = source["cameras"].get(name, {})
            settings = {k: run.get(k) for k in ("world", "cover", "ev", "distance", "quick")}
            settings["time"] = camera.get("wind_s", run.get("time"))
            if name == "cloud_gray":
                settings["cover"] = 185
            settings.update(video=source.get("video"), terrain=source.get("terrain"))
            match = conditions.setdefault(name, {})
            for k, value in settings.items():
                if value is not None and value != match.setdefault(k, value):
                    raise ValueError(f"{directory} {name} {k}={value} differs from {match[k]}")
            for k, value in camera.items():
                reference = cameras.setdefault(name, {})
                if value != reference.setdefault(k, value):
                    raise ValueError(f"{directory} {name} {k}={value} differs from {reference[k]}")
    info["camera"] = cameras
    info["conditions"] = dict(shared, per_scene=conditions)


def process(variant, scenes, info, root, sources):
    identity = variant["id"]
    all_rows, movement = defaultdict(list), defaultdict(list)
    locations = []
    for item in variant["shots"]:
        path = (root / item).resolve()
        if not path.is_dir():
            raise ValueError(f"Missing screenshot folder {path}")
        source = read_run(path.parent, False, root)
        source.update(variant=identity, frames=relative(path, root), scenes=[])
        locations.append((path, source))
    active = set()
    for item in variant["profiles"]:
        path = (root / item).resolve()
        if any(source.get("csv") == relative(path, root) for source in sources):
            raise ValueError(f"Reusing the same timing trace {path}")
        source = read_run(path.parent, True, root)
        source.update(variant=identity, csv=relative(path, root))
        for name, rows in parse_profile(path, info["warmup"], info["output"], scenes, source):
            all_rows[name].extend(rows)
            if name.endswith("_motion"):
                movement[name].append(rows)
        if "extents" in source:
            dims = source["extents"]
            label = re.match(r"\s*(\d+)\s*[xX×]\s*(\d+)", variant["rays"])
            if label and list(map(int, label.groups())) != dims[:2]:
                raise ValueError(f"{path} recorded rays {dims[:2]} differ from {variant['rays']}")
        active.update(k for k, v in source["groups"].items() if v)
        source["scenes"] = [k for k in source["ranges"] if not k.endswith("_motion")]
        sources.append(source)

    variant["groups"] = sorted(active)
    results = {key: summarize(rows) for key, rows in all_rows.items()}
    buckets = defaultdict(list)
    variant["items"] = {}
    for name, scene in scenes.items():
        images = []
        for path, source in locations:
            raw = frames(path, name, info["output"], root)
            if raw and images:
                raise ValueError(f"Multiple sources for {identity} / {name}")
            if raw:
                source["scenes"].append(name)
                images = raw
        if not images:
            if variant.get("optional") and name not in all_rows:
                continue
            raise ValueError(f"No original images for {identity} / {name}")
        if len(images) != scene.get("frames", 1):
            raise ValueError(f"Wrong number of frames for {identity} / {name} ({len(images)})")
        key = name + "_motion" if len(images) > 1 else name
        result = results.get(key)
        if result is None and not variant.get("optional"):
            raise ValueError(f"Missing independent profile for {identity} / {key}")
        entry = {"images": images, "stats": result}
        if result and len(images) > 1:
            entry.update(reference=results[name], timeline=timeline(movement[key]))
            # A frozen wind clock can suspend sky updates. Only compare
            # these rows within the dedicated temporal stability test.
            if name not in ("cloud_lock", "cloud_hover_lock"):
                buckets["motion"].extend(all_rows[key])
                buckets["reference"].extend(all_rows[name])
        elif result:
            buckets["static"].extend(all_rows[key])
        variant["items"][name] = entry
    for path, source in locations:
        if not source["scenes"]:
            raise ValueError(f"No matching PNGs in {path}")
        sources.append(source)
    variant["summary"] = {key: summarize(rows) for key, rows in buckets.items()}
    results.update(variant["summary"])
    print(identity, "static", results.get("static", {}).get("cloud"),
          "motion", results.get("motion", {}).get("cloud"))
    return [summary_row(variant, info["output"], key, m) for key, m in results.items()]


def build(file):
    root = file.parent.resolve()
    info = read_json(file)
    scenes = {s["id"]: s for s in info["scenes"]}
    variants = {v["id"]: v for v in info["variants"]}
    if not scenes or not variants or len(scenes) != len(info["scenes"]) or len(variants) != len(info["variants"]):
        raise ValueError("Need distinct scenes and variants")
    for name in (*scenes, *variants):
        if not re.fullmatch("[A-Za-z0-9][A-Za-z0-9_-]*", name) or name in {"constructor", "toString"}:
            raise ValueError(f"Invalid identifier {name}")
    if any(s in AGGREGATES or s.endswith("_motion") for s in scenes):
        raise ValueError("Scene names conflict with reserved aggregate or motion labels")
    if info["warmup"] < 0 or info.get("fps", 60) <= 0 or any(s.get("frames", 1) < 1 for s in scenes.values()):
        raise ValueError("Invalid warmup, frame rate or sequence length")
    report, sources = [], []
    for variant in variants.values():
        report.extend(process(variant, scenes, info, root, sources))
    for scene in scenes:
        if not any(scene in v["items"] for v in variants.values()):
            raise ValueError(f"No images for {scene}")
    check_sources(info, sources)
    with (root / "summary.csv").open("w", newline="", encoding="utf-8-sig") as stream:
        fields = report[0].keys() if report else ("id", "scene", "samples", "output", "rays")
        writer = csv.DictWriter(stream, fieldnames=fields)
        writer.writeheader()
        writer.writerows(report)
    info["measured"] = bool(report)
    audit = dict(manifest=file.name, warmup=info["warmup"], output=info["output"], sources=sources,
                 conditions=info["conditions"],
                 definition={"cloud": list(GROUPS), "cloud_with_water": ["cloud", "water", "water_screen"],
                             "update": ["volume", "distance"], "field_updates": ["weather", "update", "light"],
                             "memory_bytes": MEMORY,
                             "statistics": LABELS, "p95": "linear interpolation at .95*(n-1)"})
    (root / "audit.json").write_text(json.dumps(audit, ensure_ascii=False, indent=2), encoding="utf-8")
    template = Path(__file__).with_name("viewer.html").read_text(encoding="utf-8")
    data = json.dumps(info, ensure_ascii=False, separators=(",", ":")).replace("<", "\\u003c")
    (root / "index.html").write_text(template.replace("/*STUDY_DATA*/null", data), encoding="utf-8")
    print(root / "index.html")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path)
    build(parser.parse_args().manifest)
