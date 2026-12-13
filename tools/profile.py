"""Summarize only the explicitly sampled intervals from voxel-gpu.csv."""
import csv
import sys
from collections import defaultdict
from statistics import median
from math import ceil

groups = defaultdict(list)
with open(sys.argv[1], encoding="utf8", newline="") as stream:
    for row in csv.DictReader(stream):
        if row["scene"] != "warmup":
            groups[row["scene"], row["width"], row["height"]].append(row)

if not groups:
    sys.exit("No sampled frames. Run the capture client with Vulkan and classic transparency.")

out = csv.writer(sys.stdout, lineterminator="\n")
times = ["gpu_frame_ms", "before_ms", "upload_ms", "irradiance_ms", "volume_ms", "lighting_ms",
         "resolve_ms", "copy_ms", "after_ms", "cpu_record_ms", "cpu_interval_ms"]
out.writerow(["scene", "width", "height", "samples"] + ["p50_" + t for t in times] +
             ["p95_gpu_frame_ms", "p95_cpu_interval_ms", "p50_vma_local_allocated_mib",
              "p50_vma_local_reserved_mib", "p50_hybrid_mib", "max_upload_kib", "upload_frames"])
for key, rows in groups.items():
    def values(name):
        return [float(r[name]) for r in rows]

    def p95(name):
        return sorted(values(name))[ceil(.95 * len(rows)) - 1]

    sizes = ["vma_local_allocated_bytes", "vma_local_reserved_bytes", "hybrid_bytes"]
    uploads = values("upload_bytes")
    out.writerow([*key, len(rows)] + [round(median(values(t)), 4) for t in times] +
                 [p95("gpu_frame_ms"), p95("cpu_interval_ms")] +
                 [round(median(values(s)) / 1048576, 2) for s in sizes] +
                 [max(uploads) / 1024, sum(v > 0 for v in uploads)])
