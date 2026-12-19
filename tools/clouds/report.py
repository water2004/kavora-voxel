"""Build an offline comparison from raw runScenes PNGs and independent GPU traces.

Usage: python tools/clouds/report.py <directory>/study.json
Paths are relative to the manifest, including the image folders and CSVs.
This tool never creates, decompresses or rewrites a pixel in the screenshots.
"""
import argparse
import csv
import itertools
import json
import math
import re
import statistics
import struct
from collections import defaultdict
from pathlib import Path

# Includes atmospheric sky-view work and the entire reflection map, even
# where shared with other effects. Never add quantiles of separate passes.
GROUPS = {
    "sky": ["skyview"],
    "weather": ["cloud_noise", "cloud_spectrum", "cloud_weather", "cloud_climate"],
    "volume": ["cloud_profile", "cloud_voxels"],
    "distance": ["cloud_distance_y", "cloud_distance_x", "cloud_distance_z"],
    "light": ["cloud_light"],
    "shadow": ["cloud_shadow", "cloud_rows", "cloud_columns"],
    "environment": ["map_features", "map_scatter", "map_compose", "environment"],
    "trace": ["cloud_features", "cloud_scatter", "cloud_compose", "volume", "cloud_trace"],
    "resolve": ["cloud_reconstruct", "cloud_composite"],
}
MEMORY = {"driver": "driver_local_usage_bytes", "allocated": "vma_local_allocated_bytes",
          "reserved": "vma_local_reserved_bytes", "renderer": "hybrid_bytes"}


def quantile(values, q):
    v = sorted(values)
    fraction, i = math.modf(q * (len(v) - 1))
    i = int(i)
    return v[i] + (v[min(i + 1, len(v)-1)] - v[i]) * fraction


def summarize(rows):
    result = {"n": len(rows)}
    for key in rows[0]:
        values = [r[key] for r in rows]
        result[key] = [round(statistics.median(values), 5),
                       round(quantile(values, .95), 5),
                       round(statistics.mean(values), 5),
                       round(max(values), 5)]
    return result


def parse_profile(path, warm, expected, scenes):
    shots = defaultdict(list)
    with path.open(encoding="utf-8-sig", newline="") as stream:
        reader = csv.DictReader(stream)
        fields = set(reader.fieldnames or ())
        if "environment_ms" not in fields or not {"volume_ms", "cloud_trace_ms"} & fields:
            raise ValueError(f"Expected per-pass Vulkan timestamps in {path}")
        unknown = {f for f in fields if f.startswith(("cloud_", "map_")) and f.endswith("_ms")}
        unknown -= {s+"_ms" for group in GROUPS.values() for s in group}
        if unknown:
            raise ValueError(f"Unaccounted cloud stages {unknown}")
        for r in reader:
            name = r["scene"]
            if name.removesuffix("_motion") not in scenes:
                continue
            if [int(r["width"]), int(r["height"])] != expected:
                raise ValueError(f"Resolution changed within {path} at frame {r['frame']}")
            times = {k: sum(float(r.get(s + "_ms", 0)) for s in group) for k, group in GROUPS.items()}
            times["cloud"] = sum(times.values())
            times["gpu"] = float(r["gpu_frame_ms"])
            times["update"] = times["volume"] + times["distance"]
            for k in ("water", "horizon", "froxel", "integrate", "temporal"):
                times[k] = float(r[k+"_ms"])
            for k, field in MEMORY.items():
                times[k] = int(r[field]) / 1048576 if int(r[field]) >= 0 else -1
            if times["gpu"] <= 0 or times["cloud"] > times["gpu"] + .005 or not all(map(math.isfinite, times.values())):
                raise ValueError(f"Bad timestamps in {path} at frame {r['frame']}")
            shots[name].append(times)
    for name, rows in shots.items():
        # Motion follows a complete static warmup. Retain all of it,
        # including the most expensive entering strips and weather changes.
        skip = 0 if name.endswith("_motion") else warm
        if len(rows) <= skip:
            raise ValueError(f"{path} {name}: insufficient frames after {skip} warmup samples")
        yield name, rows[skip:]


def image_header(path):
    with path.open("rb") as stream:
        h = stream.read(24)
    if len(h) != 24 or h[:8] != b"\x89PNG\r\n\x1a\n" or h[12:16] != b"IHDR":
        raise ValueError(f"Not a PNG: {path}")
    return list(struct.unpack(">II", h[16:]))


def frames(directory, name, output, root):
    still = directory / (name + ".png")
    frames = sorted(directory.glob(name + "-[0-9][0-9][0-9].png"))
    if frames and still.exists():
        raise ValueError(f"Ambiguous sequence and still: {still}")
    if not frames:
        frames = [still] if still.exists() else []
    for i, image in enumerate(frames):
        if image != still and image.name != f"{name}-{i:03d}.png":
            raise ValueError(f"Discontinuous sequence at {image}")
        if image_header(image) != output:
            raise ValueError(f"Unexpected PNG dimensions: {image}")
    return [p.relative_to(root).as_posix() for p in frames]


def build(file):
    root = file.parent.resolve()
    info = json.loads(file.read_text(encoding="utf-8-sig"))
    scenes = {s["id"]: s for s in info["scenes"]}
    if len(scenes) != len(info["scenes"]):
        raise ValueError("Repeated scenes")
    report = []
    for variant in info["variants"]:
        shots = defaultdict(list)
        locations = [root / p for p in variant["shots"]]
        profiles = variant["profiles"]
        for path in profiles:
            for name, rows in parse_profile(root / path, info["warmup"], info["output"], scenes):
                shots[name].extend(rows)
        results = {}
        variant["items"] = {}
        for name, scene in scenes.items():
            images = list(itertools.chain.from_iterable(frames(p, name, info["output"], root) for p in locations))
            if not images:
                if variant.get("optional"):
                    continue
                raise ValueError(f"No original images for {variant['id']} / {name}")
            if len(images) != scene.get("frames", 1):
                raise ValueError(f"Wrong number of frames for {variant['id']} / {name} ({len(images)})")
            key = name + "_motion" if len(images) > 1 else name
            metrics = summarize(shots[key]) if shots.get(key) else None
            if metrics is None and not variant.get("optional"):
                raise ValueError(f"Missing independent profile for {variant['id']} / {key}")
            variant["items"][name] = {"images": images, "stats": metrics}
        for key, rows in list(shots.items()):
            if rows:
                results[key] = summarize(rows)
        for kind in ("static", "motion"):
            keys = [k for k in shots if k.endswith("_motion") == (kind == "motion")]
            aggregate = list(itertools.chain.from_iterable(shots[k] for k in keys))
            if aggregate:
                results[kind] = summarize(aggregate)
        for key, metrics in results.items():
            row = {"id": variant["id"], "scene": key, "samples": metrics["n"]}
            for field, values in metrics.items():
                if field == "n":
                    continue
                unit = "MiB" if field in MEMORY else "ms"
                for label, value in zip(("median", "p95", "mean", "max"), values):
                    row[f"{field}_{unit}_{label}"] = value
            report.append(row)
        print(variant["id"], "static", results.get("static", {}).get("cloud"),
              "motion", results.get("motion", {}).get("cloud"))
    if not report:
        raise ValueError("No timestamp data")
    with (root / "summary.csv").open("w", newline="", encoding="utf-8-sig") as stream:
        writer = csv.DictWriter(stream, fieldnames=report[0].keys())
        writer.writeheader()
        writer.writerows(report)
    template = Path(__file__).with_name("viewer.html").read_text(encoding="utf-8")
    data = json.dumps(info, ensure_ascii=False, separators=(",", ":")).replace("<", "\\u003c")
    (root / "index.html").write_text(template.replace("/*STUDY_DATA*/null", data), encoding="utf-8")
    print(root / "index.html")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path)
    build(parser.parse_args().manifest)
