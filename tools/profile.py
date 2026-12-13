"""Summarize only the explicitly sampled intervals from voxel-gpu.csv."""
import csv
import sys
from collections import defaultdict
from statistics import median
from math import ceil

# The live shader reviewer can replay the same route in one session.
# Use only the last run of each scene when explicitly requested.
latest = "--latest" in sys.argv[2:]
groups = defaultdict(list)
previous = None
with open(sys.argv[1], encoding="utf8", newline="") as stream:
    for row in csv.DictReader(stream):
        key = row["scene"], row["width"], row["height"]
        if row["scene"] != "warmup":
            if latest and key != previous:
                groups[key].clear()
            groups[key].append(row)
        previous = key

if not groups:
    sys.exit("No sampled frames. Run the capture client with Vulkan and classic transparency.")

out = csv.writer(sys.stdout, lineterminator="\n")
columns = list(next(iter(groups.values()))[0])
times = columns[columns.index("gpu_frame_ms"):columns.index("after_ms")+1] + ["cpu_record_ms", "cpu_interval_ms"]
streaming = "cpu_distant_ms" in columns
if streaming:
    times += ["cpu_local_ms", "cpu_distant_ms"]
device = "driver_local_usage_bytes" in columns
extra = ["isolated", "p50_driver_local_usage_mib", "p50_driver_local_budget_mib"] if device else []
if streaming:
    extra += ["p95_cpu_local_ms", "p95_cpu_distant_ms", "max_distant_upload_kib", "max_pending_chunks"]
out.writerow(["scene", "width", "height", "samples"] + ["p50_" + t for t in times] +
             ["p95_gpu_frame_ms", "p95_cpu_interval_ms", "p50_vma_local_allocated_mib",
              "p50_vma_local_reserved_mib", "p50_hybrid_mib", "max_upload_kib", "upload_frames"] + extra)
for key, rows in groups.items():
    def values(name):
        return [float(r[name]) for r in rows]

    def p95(name):
        return sorted(values(name))[ceil(.95 * len(rows)) - 1]

    sizes = ["vma_local_allocated_bytes", "vma_local_reserved_bytes", "hybrid_bytes"]
    uploads = values("upload_bytes")
    measurements = []
    if device:
        measurements = [rows[0]["isolated"]]
        for field in ["driver_local_usage_bytes", "driver_local_budget_bytes"]:
            observed = [v for v in values(field) if v >= 0]
            measurements.append(round(median(observed) / 1048576, 2) if observed else "")
    if streaming:
        measurements += [p95("cpu_local_ms"), p95("cpu_distant_ms"),
                         max(values("distant_upload_bytes")) / 1024, int(max(values("pending_chunks")))]
    out.writerow([*key, len(rows)] + [round(median(values(t)), 4) for t in times] +
                 [p95("gpu_frame_ms"), p95("cpu_interval_ms")] +
                 [round(median(values(s)) / 1048576, 2) for s in sizes] +
                 [max(uploads) / 1024, sum(v > 0 for v in uploads), *measurements])
