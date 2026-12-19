"""CPU-only tests. Fixture timestamps are synthetic and never enter a study."""
import csv
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import report


class TimingTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.file = self.root / "gpu.csv"
        self.path = self.root / "run.json"
        self.path.write_text('{"profile":true,"samples":3}', encoding="utf-8")
        self.scenes = {"test": {"frames": 3}}
        self.rows = []
        for i, value in enumerate((99, 1, 2, 4, 2, 3)):
            # One excluded warmup, two stationary reference frames, three motion frames.
            row = dict(scene="test" if i < 3 else "test_motion", frame=i+100,
                       width=1920, height=1080, gpu_frame_ms=120, isolated="false",
                       environment_ms=.4, cloud_trace_ms=value, cloud_composite_ms=.5,
                       cloud_voxels_ms=.2, cloud_distance_y_ms=.3, skyview_ms=.1)
            row.update({k + "_ms": .1 for k in report.SHARED})
            row.update({k: 2097152 for k in report.MEMORY.values()})
            self.rows.append(row)

    def write_rows(self):
        with self.file.open("w", newline="", encoding="utf-8") as stream:
            writer = csv.DictWriter(stream, fieldnames=self.rows[0])
            writer.writeheader()
            writer.writerows(self.rows)

    def parse(self):
        self.write_rows()
        self.audit = report.read_run(self.root, True, self.root)
        return dict(report.parse_profile(self.file, 1, [1920, 1080], self.scenes, self.audit))

    def test_cost_and_motion_alignment(self):
        steady, moving = self.parse().values()
        self.assertEqual(len(steady), 2)
        stats = report.summarize(moving)
        self.assertEqual(stats["cloud"][:2], [4.5, 5.4])
        self.assertEqual(stats["cloud_with_water"][:2], [4.7, 5.6])
        self.assertEqual(stats["update"][0], .5)
        self.assertEqual(stats["driver"][0], 2)
        self.assertEqual(self.audit["ranges"]["test_motion"],
                         dict(first=103, skipped=0, start=103, last=105, count=3))
        self.assertEqual(report.timeline([moving])["cloud"], [55000, 35000, 45000])

    def test_distant_cloud_costs_are_charged(self):
        for row in self.rows:
            row.update(cloud_distant_ms=.3, cloud_horizon_ms=.2)
        stats = report.summarize(self.parse()["test_motion"])
        self.assertEqual(stats["cloud"][0], 5.)
        self.assertEqual(stats["update"][0], 1.)

    def test_per_frame_sum_precedes_percentiles(self):
        for i, row in enumerate(self.rows):
            row["cloud_trace_ms"] = 10 if i == 3 else 0
            row["cloud_composite_ms"] = 10 if i == 4 else 0
        stats = report.summarize(self.parse()["test_motion"])
        self.assertEqual(stats["cloud"][0], 11)
        self.assertEqual(stats["trace"][0] + stats["resolve"][0], 0)

    def test_capture_or_unverified_trace_rejected(self):
        for run in ({"profile": False}, {}):
            self.path.write_text(json.dumps(run), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "profile"):
                self.parse()
        self.path.write_text('{"profile":true}', encoding="utf-8")
        (self.root / "console.log").write_text("Cloud study test at (0,0,0), readback true")
        with self.assertRaisesRegex(ValueError, "readback"):
            self.parse()

    def test_vsync_and_generation_rejected(self):
        options = self.root / "options.txt"
        options.write_text("enableVsync:true")
        with self.assertRaisesRegex(ValueError, "VSync"):
            self.parse()
        options.write_text("enableVsync:false")
        (self.root / "kavora-voxel.json").write_text('{"frame_generation":1}')
        with self.assertRaisesRegex(ValueError, "Frame generation"):
            self.parse()

    def test_dropped_motion_tail_or_gap_rejected(self):
        self.rows[-1]["frame"] += 1
        with self.assertRaisesRegex(ValueError, "contiguous"):
            self.parse()
        self.rows.pop()
        with self.assertRaisesRegex(ValueError, "contiguous"):
            self.parse()

    def test_new_cloud_stage_and_bad_time_rejected(self):
        self.rows[1]["cloud_trace_ms"] = float("nan")
        with self.assertRaisesRegex(ValueError, "invalid"):
            self.parse()
        self.rows[0]["cloud_unaccounted_ms"] = 2
        with self.assertRaisesRegex(ValueError, "Unaccounted"):
            self.parse()

    def test_missing_memory_is_not_zero(self):
        self.rows[-1]["driver_local_usage_bytes"] = -1
        result = report.summarize(self.parse()["test_motion"])
        self.assertIsNone(result["driver"][0])

    def test_driver_polled_only_at_retirement_and_phase_closure(self):
        for i, row in enumerate(self.rows):
            row["frame"] = 92 + i
            row["after_ms"] = .125
            marks = {k: v for k, v in row.items() if k.endswith("_ms") and k != "gpu_frame_ms"}
            head = {k: v for k, v in row.items() if k not in marks}
            self.rows[i] = {**head, "before_ms": 120 - sum(marks.values()), **marks}
        sampled = self.parse()
        self.assertIsNone(report.summarize(sampled["test"])["driver"][0])
        self.assertEqual(self.audit["driver_polls"]["test_motion"], [96])
        self.assertEqual(report.summarize(sampled["test_motion"])["driver"][0], 2)
        self.rows[4]["after_ms"] = .75
        with self.assertRaisesRegex(ValueError, "Inconsistent"):
            self.parse()

    def test_mixed_world_study_but_matched_scenes(self):
        sources = [{"directory": scene, "variant": "a", "scenes": [scene],
                    "run": dict(world=world, time=t, distance=d), "cameras": {}}
                   for scene, world, t, d in (("plain", "run", 120, 10), ("peak", "alpine", 1440, 12))]
        info = {"output": [1, 1]}
        report.check_sources(info, sources)
        self.assertEqual(info["conditions"]["per_scene"]["peak"]["time"], 1440)
        sources[1]["scenes"] = ["plain"]
        with self.assertRaisesRegex(ValueError, "world"):
            report.check_sources(info, sources)

    def test_matching_wind_overrides(self):
        sources = [{"directory": name, "variant": name, "scenes": ["plain"],
                    "run": dict(time=base), "cameras": {"plain": {"wind_s": 1440}}}
                   for name, base in (("a", 120), ("b", 300))]
        report.check_sources({"output": [1, 1]}, sources)
        sources[1]["cameras"]["plain"]["wind_s"] = 120
        with self.assertRaisesRegex(ValueError, "time"):
            report.check_sources({"output": [1, 1]}, sources)

    def test_mismatched_camera_rejected(self):
        sources = [{"directory": "test", "variant": var, "run": {}, "scenes": ["test"],
                    "cameras": {"test": {"yaw": yaw}}} for var, yaw in (("a", 0), ("b", 1))]
        with self.assertRaisesRegex(ValueError, "yaw"):
            report.check_sources({"output": [1, 1]}, sources)

    @patch.object(report, "frames", return_value=["test-000.png", "test-001.png", "test-002.png"])
    def test_motion_start_not_counted_as_a_static_scene(self, _):
        self.write_rows()
        folder = self.root / "shot" / "png"
        folder.mkdir(parents=True)
        v = {"id": "trial", "rays": "640 × 360", "shots": ["shot/png"], "profiles": ["gpu.csv"]}
        results = report.process(v, self.scenes, {"warmup": 1, "output": [1920, 1080]}, self.root, [])
        self.assertEqual({r["scene"] for r in results}, {"test", "test_motion", "reference", "motion"})
        self.assertEqual(v["items"]["test"]["reference"]["n"], 2)
        self.assertEqual(v["summary"]["motion"]["n"], 3)


if __name__ == "__main__":
    unittest.main()
