"""Summarize a runScenes -Dvoxel.cloudCompare=moving capture with four equal blocks."""
import argparse
import csv
from itertools import groupby
from pathlib import Path
import numpy as np


def summarize(path):
    with path.open(newline="") as f:
        frames = list(csv.DictReader(f))
    samples = {}
    totals = {}
    for name, rows in groupby(frames, lambda f: f["scene"]):
        scene, _, level = name.rpartition("-")
        if level not in ("standard", "detailed"):
            continue
        block = list(rows)
        # Eliminate resource setup, history reset and screenshots. The CPU
        # interval ending at frame i+1 measures the frame starting at i.
        if len(block) < 24:
            raise ValueError(f"Too few frames in {name}. Use -Dvoxel.samples=256")
        for i in range(12, len(block)-4):
            r = block[i]
            key = r["width"], r["height"], scene, level
            view = sum(float(r[p+"_ms"]) for p in ("cloud_features","cloud_scatter","cloud_compose","volume"))
            sky = sum(float(r[p+"_ms"]) for p in ("map_features","map_scatter","map_compose","environment"))
            data = dict(frame=float(r["gpu_frame_ms"]), cpu=float(block[i+1]["cpu_interval_ms"]),
                        record=float(r["cpu_record_ms"]), view=view, environment=sky, combined=view+sky)
            for p in ("cloud_features","cloud_scatter","cloud_compose","volume","map_scatter"):
                data[p] = float(r[p+"_ms"])
            for p in ("hybrid","vma_local_allocated","driver_local_usage"):
                data[p+"_MiB"] = int(r[p+"_bytes"])/2**20
            samples.setdefault(key, []).append(data)
            totals.setdefault((*key[:2],"all",level), []).append(data)
    for w,h,scene,level in samples:
        if any((w,h,scene,x) not in samples for x in ("standard","detailed")):
            raise ValueError("Unpaired scene "+scene)
    if not samples:
        raise ValueError("No comparison markers")
    for (w,h,scene,level), values in (samples | totals).items():
        row = dict(width=w, height=h, scene=scene, level=level, frames=len(values))
        for metric in values[0]:
            column = [v[metric] for v in values]
            for q in ([50] if metric.endswith("_MiB") else [50,90]):
                row[f"{metric}_p{q}"] = round(float(np.percentile(column,q)),4)
        if level=="detailed" and row["cloud_scatter_p50"] <= row["volume_p50"]:
            raise ValueError(f"{scene} did not use the predicted path. Check device support and memory.")
        yield row


if __name__ == "__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("capture", type=Path)
    args=parser.parse_args()
    result=list(summarize(args.capture))
    with args.capture.with_name("summary.csv").open("w",newline="") as f:
        writer=csv.DictWriter(f,list(result[0]))
        writer.writeheader()
        writer.writerows(result)
    for row in result:
        print(*[row[k] for k in ("scene","level","frames","frame_p50","frame_p90","view_p50","environment_p90",
                                 "cloud_scatter_p50","hybrid_MiB_p50")])
