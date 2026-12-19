"""Screen-space diagnostics for raw runScenes PNG sequences. CPU only.

Run from a checkout to read the Scene.java sweep metadata automatically.
  python stability.py RUN --scene cloud_pan --roi 0,0,1,.8 --out REPORT
  python stability.py RUN --scene cloud_pierce --reference SETTLED_RUN --out REPORT
See stability.md for definitions, expected controls and limitations.
"""
from __future__ import annotations

import argparse
import csv
import json
import math
import os
import re
from dataclasses import dataclass
from pathlib import Path

# Each process uses only one CPU worker. Run below interactive workloads.
for key in ("OPENBLAS_NUM_THREADS", "MKL_NUM_THREADS", "OMP_NUM_THREADS", "NUMEXPR_NUM_THREADS",
            "VECLIB_MAXIMUM_THREADS", "BLIS_NUM_THREADS"):
    os.environ[key] = "1"
if __name__ == "__main__":
    if os.name == "nt":
        import ctypes
        process = ctypes.c_void_p(-1)  # GetCurrentProcess pseudo-handle, including 64-bit Windows
        if not ctypes.windll.kernel32.SetPriorityClass(process, 0x40):  # IDLE_PRIORITY_CLASS
            raise ctypes.WinError()
    elif hasattr(os, "nice"):
        os.nice(15)

import numpy as np
from PIL import Image
from scipy import ndimage as nd

JAVA = Path("src/testmod/java/dev/voxel/test/Scene.java")
MODES = ("auto", "fixed", "pan", "translate", "flight", "weather")
F32 = np.float32


def magnitude(x):
    return np.sqrt(np.mean(x * x, axis=1))


def zero_mean(x):
    return x - x.mean(axis=1, keepdims=True)


def quantile(values, q=.5):
    return float(np.quantile(values, q)) if len(values) else None


def sample(image, x, y):
    return nd.map_coordinates(image, (y, x), order=1, prefilter=False, mode="nearest")


def camera_basis(yaw, pitch):
    # Columns are right, down, forward for Minecraft's +Z south convention.
    y, p = math.radians(yaw), math.radians(pitch)
    c, s, a, b = math.cos(y), math.sin(y), math.cos(p), math.sin(p)
    return np.array([[-c, s*b, -s*a], [0., -a, -b], [-s, -c*b, c*a]])


def project(h, x, y):
    z = h[2, 0]*x + h[2, 1]*y + h[2, 2]
    return ((h[0, 0]*x + h[0, 1]*y + h[0, 2])/z,
            (h[1, 0]*x + h[1, 1]*y + h[1, 2])/z)


@dataclass
class Capture:
    directory: Path
    files: list[Path]
    run: dict
    scene: str
    pose: dict
    mode: str
    sweep: list[float]
    metadata: str

    def basis(self, i):
        t = i / (len(self.files)-1)
        return camera_basis(self.sweep[3]*t, self.pose.get("pitch", 0.) + self.sweep[4]*t)


def duration(source, scene, run, moving):
    # An early termination can still leave contiguous PNGs. Fitting an
    # entire sweep to a truncated sequence would invent camera rotation.
    capture = source.with_name("Capture.java")
    if not capture.exists() or not run:
        return None
    text = capture.read_text(encoding="utf-8")
    match = re.search(r"int duration\s*=\s*switch\s*\(scene\)\s*\{(.*?)\};", text, re.S)
    if match:
        for keys, value in re.findall(r"case\s+([A-Z0-9_,\s]+?)\s*->\s*(BURST|\d+)\s*;", match[1]):
            if scene.upper() in [name.strip() for name in keys.split(",")]:
                return run.get("burst") if value == "BURST" else int(value)
        fallback = re.search(r"scene\.sweep\s*==\s*null\s*\?\s*BURST\s*:\s*(\d+)", match[1])
        if fallback:
            return int(fallback[1]) if moving else run.get("burst")
    return None


def load_capture(directory, args):
    directory = directory.resolve()
    if directory.name == "png":
        directory = directory.parent
    scene = args.scene.lower()
    files = sorted((directory / "png").glob(scene + "-[0-9]*.png"))
    if len(files) < 3 or any(f.name != f"{scene}-{i:03d}.png" for i, f in enumerate(files)):
        raise ValueError(f"Need >=3 contiguous {scene}-000.png etc under {directory}/png")
    runfile = directory / "run.json"
    run = json.loads(runfile.read_text(encoding="utf-8-sig")) if runfile.exists() else {}
    if run.get("profile"):
        raise ValueError("Readback-free profiles cannot supply images")
    log = next((directory / f for f in ("console.log", "latest.log") if (directory / f).exists()), None)
    text = log.read_text(encoding="utf-8-sig", errors="replace") if log else ""
    record = re.search(rf"Cloud study {re.escape(scene)} at \((.+?)\), yaw (.+?), pitch (.+?), FOV (.+?),", text)
    pose = {}
    if record:
        pose = dict(xyz=[float(x) for x in record[1].split(",")], yaw=float(record[2]),
                    pitch=float(record[3]), fov=float(record[4]))
    wind = re.search(rf"Cloud clock {re.escape(scene)} ([+\-.0-9Ee]+) s", text)
    if wind:
        pose["clock"] = float(wind[1])
    weather = re.search(rf"Sampling voxel scene {re.escape(scene)} at (\d+) ticks, rain ([0-9.]+)", text)
    if weather:
        pose.update(daytime=int(weather[1]), rain=round(float(weather[2]), 1))
    if args.fov is not None:
        pose["fov"] = args.fov
    if args.pitch is not None:
        pose["pitch"] = args.pitch
    sweep = [0.]*5
    metadata = "no sweep recorded"
    if args.source.is_file():
        source = args.source.read_text(encoding="utf-8")
        match = re.search(rf"\b{re.escape(scene.upper())}\(([^()]*?)(?:,\s*new Sweep\(([^()]*)\))?\)", source)
        if match:
            base = [float(x.strip().rstrip("f")) for x in match[1].split(",")]
            if len(base) >= 6:
                pose.setdefault("pitch", base[4])
                metadata = "Scene.java"
            if match[2]:
                sweep = [float(x.strip().rstrip("f")) for x in match[2].split(",")]
    if scene == "cloud_glide":
        metadata = "Capture.java cloud_glide"
        sweep = [30., 37., 25., 17., 0.]
    if metadata != "no sweep recorded":
        expected = duration(args.source, scene, run, any(sweep))
        if expected is not None and expected != len(files):
            raise ValueError(f"{scene}: expected {expected} frames, got {len(files)}")
    if args.turn is not None:
        sweep[3:] = args.turn
        metadata = "--turn"
    mode = args.mode
    if mode == "auto":
        if scene == "cloud_front":
            mode = "weather"
        elif any(sweep[:3]):
            mode = "flight" if abs(sweep[1]) > 20 or any(sweep[3:]) else "translate"
        elif any(sweep[3:]):
            mode = "pan"
        elif metadata == "no sweep recorded":
            raise ValueError("Unknown camera path. Pass --mode fixed, pan, translate, flight or weather")
        else:
            mode = "fixed"
    if any(sweep[3:]) and not ("fov" in pose and "pitch" in pose):
        raise ValueError("Rotation needs the captured vertical --fov and starting --pitch in degrees")
    if mode in ("fixed", "weather") and any(sweep):
        raise ValueError(f"{mode} conflicts with nonzero camera sweep {sweep}")
    return Capture(directory, files, run, scene, pose, mode, sweep, metadata)


def verify_reference(primary, ref):
    if primary.directory.samefile(ref.directory):
        raise ValueError("The same capture cannot be its own reference")
    if len(primary.files) != len(ref.files) or primary.pose != ref.pose or primary.sweep != ref.sweep:
        raise ValueError("Reference needs identical camera metadata and frame count")
    if primary.scene != ref.scene or primary.mode != ref.mode:
        raise ValueError("Reference scene or path differs")
    for key in ("world", "quick", "time", "cover", "distance", "ev", "width", "height", "mode", "full", "build"):
        if primary.run.get(key) != ref.run.get(key):
            raise ValueError(f"Different {key} in reference")


class Grid:
    """Uniform, nonoverlapping patches and sparse samples for registration."""

    def __init__(self, cap, args):
        with Image.open(cap.files[0]) as image:
            self.output = image.size
        scale = self.scale = args.scale
        width, height = self.output
        self.w, self.h = width//scale, height//scale
        self.pan = any(cap.sweep[3:])
        self.wide = cap.mode in ("flight", "translate") or (cap.mode == "pan" and not self.pan)
        self.mode = cap.mode
        focal = self.h / (2*math.tan(math.radians(cap.pose.get("fov", 90))/2))
        self.K = np.array([[focal, 0., (self.w-1)*.5], [0., focal, (self.h-1)*.5], [0., 0., 1.]])
        self.Kinv = np.linalg.inv(self.K)
        x0, y0, x1, y1 = args.roi
        if not 0 <= x0 < x1 <= 1 or not 0 <= y0 < y1 <= 1:
            raise ValueError("ROI must be x0,y0,x1,y1 within [0,1]")
        size = self.size = args.tile//scale
        if size < 12:
            raise ValueError("Tile side must cover >=12 reduced pixels")
        nx = self.nx = int((x1-x0)*self.w)//size
        ny = self.ny = int((y1-y0)*self.h)//size
        if nx*ny < 6:
            raise ValueError("Need >=6 analysis tiles. Increase ROI or decrease --tile")
        self.x0 = round(((x1+x0)*self.w-nx*size)/2)
        self.y0 = round(((y1+y0)*self.h-ny*size)/2)
        iy, ix = np.mgrid[:ny, :nx]
        oy = self.y0 + iy.reshape(-1, 1)*size
        ox = self.x0 + ix.reshape(-1, 1)*size
        yy, xx = np.mgrid[:size, :size]
        self.x = (ox+xx.reshape(1, -1)).astype(F32)
        self.y = (oy+yy.reshape(1, -1)).astype(F32)
        self.cx = self.x.mean(axis=1)
        self.cy = self.y.mean(axis=1)
        steps = np.linspace(1, size-2, min(size-2, 11)).round().astype(int)
        self.anchor = (steps[:, None]*size + steps).ravel()
        self.ax = self.x[:, self.anchor].astype(int)
        self.ay = self.y[:, self.anchor].astype(int)
        self.roi = [int(p*scale) for p in (self.x0, self.y0, self.x0+nx*size, self.y0+ny*size)]

    def tiles(self, frame):
        a = frame[self.y0:self.y0+self.ny*self.size, self.x0:self.x0+self.nx*self.size]
        return a.reshape(self.ny, self.size, self.nx, self.size).transpose(0, 2, 1, 3).reshape(len(self.cx), -1)

    def box(self, tile):
        return [int(self.x[tile, 0]*self.scale), int(self.y[tile, 0]*self.scale),
                self.size*self.scale, self.size*self.scale]


class Frame:
    def __init__(self, cap, i, grid, reference=False):
        self.index = i
        self.basis = cap.basis(i)
        with Image.open(cap.files[i]) as image:
            if image.size != grid.output or image.format != "PNG":
                raise ValueError(f"Resolution/format changed at {cap.files[i]}")
            luma = image.convert("L")
            if grid.scale > 1:
                luma = luma.reduce(grid.scale)
            y = np.asarray(luma, dtype=F32)[:grid.h, :grid.w]
        self.y = nd.gaussian_filter(y, .72)
        self.samples = grid.tiles(self.y)
        self.low = nd.gaussian_filter(y, 2.3)
        self.detail = magnitude(self.samples-grid.tiles(self.low))
        self.contrast = self.samples.std(axis=1)
        if reference:
            return
        self.spline = nd.spline_filter(self.y, order=3, output=F32, mode="mirror")
        self.pyramid = [self.low, self.y]
        if grid.wide:
            self.pyramid.insert(0, nd.gaussian_filter(y, 5.))


class Motion:
    """Rotational camera map plus one local inverse-compositional LK translation per tile."""

    def __init__(self, a, b, grid):
        self.h = ((grid.K @ b.basis.T @ a.basis @ grid.Kinv).astype(F32)
                  if grid.pan else np.eye(3, dtype=F32))
        ax, ay = grid.ax, grid.ay
        base_x, base_y = project(self.h, ax.astype(F32), ay.astype(F32))
        u = np.zeros_like(grid.cx)
        v = np.zeros_like(grid.cy)
        limits = [(4, 3.5), (3, 1.8), (3, .9)] if grid.wide else [(2, .85), (2, .65)]
        for template, image, (iterations, step) in zip(a.pyramid, b.pyramid, limits):
            cur = template[ay, ax]
            gx = zero_mean((template[ay, ax+1]-template[ay, ax-1])*.5)
            gy = zero_mean((template[ay+1, ax]-template[ay-1, ax])*.5)
            # Project a local contrast change out of the flow gradient.
            # Otherwise a dimming sky can look like subpixel movement.
            ac = zero_mean(cur)
            denom = (ac*ac).mean(axis=1, keepdims=True)+.05
            gx -= ac*((gx*ac).mean(axis=1, keepdims=True)/denom)
            gy -= ac*((gy*ac).mean(axis=1, keepdims=True)/denom)
            xx = (gx*gx).mean(axis=1)
            xy = (gx*gy).mean(axis=1)
            yy = (gy*gy).mean(axis=1)
            ridge = .012*(xx+yy) + .006
            xx += ridge
            yy += ridge
            inv_det = 1./(xx*yy-xy*xy)
            for _ in range(iterations):
                difference = sample(image, base_x+u[:, None], base_y+v[:, None]) - cur
                # Centered gradients cancel a spatially constant brightness step.
                dx = (gx*difference).mean(axis=1)
                dy = (gy*difference).mean(axis=1)
                du = (xy*dy-yy*dx)*inv_det
                dv = (xy*dx-xx*dy)*inv_det
                ratio = step/np.maximum(step, np.hypot(du, dv))
                u += ratio*du
                v += ratio*dv
        self.u, self.v = u, v
        tx, ty = project(self.h, grid.cx, grid.cy)
        self.x, self.y = tx+u, ty+v
        self.motion = np.hypot(self.x-grid.cx, self.y-grid.cy) * grid.scale
        self.extra = np.hypot(u, v) * grid.scale
        # Shape consistency uses the low-frequency image. A high-frequency
        # flicker must not disqualify a patch from the flicker measurement.
        low = a.low[ay, ax]
        ref = sample(b.low, base_x+u[:, None], base_y+v[:, None])
        self.error = (low-ref).std(axis=1)
        self.contrast = np.maximum(low.std(axis=1), ref.std(axis=1))

    def roundtrip(self, other, grid):
        x = (self.x-grid.cx[0])/grid.size
        y = (self.y-grid.cy[0])/grid.size
        u = sample(other.u.reshape(grid.ny, grid.nx), x, y)
        v = sample(other.v.reshape(grid.ny, grid.nx), x, y)
        rx, ry = project(other.h, self.x, self.y)
        return np.hypot(rx+u-grid.cx, ry+v-grid.cy)


@dataclass
class Aligned:
    visible: np.ndarray
    good: np.ndarray
    motion: np.ndarray
    fb: np.ndarray
    raw_rms: np.ndarray
    rotation_rms: np.ndarray
    change: np.ndarray
    signal: np.ndarray
    drift: float
    gain: float


def photometric(current, target, valid):
    # Robust fit of a single scene-wide affine brightness change from
    # aligned tile means. Local phenomena remain in the measurement.
    if not valid.any():
        return 1., 0., 0.
    x = target[valid].mean(axis=1)
    delta = current[valid].mean(axis=1) - x
    drift = float(np.median(delta))
    gradient = x-np.median(x)
    mask = np.abs(gradient) > 10
    slope = 0.
    if mask.sum() >= 6:
        slope = float(np.clip(np.median((delta[mask]-drift)/gradient[mask]), -.25, .25))
    return 1+slope, float(np.median(delta-slope*x)), drift


def align(a, b, forward, reverse, grid):
    x, y = project(forward.h, grid.x, grid.y)
    anchors = grid.anchor
    pure_rotation = nd.map_coordinates(b.spline, (y[:, anchors], x[:, anchors]), order=3,
                                       prefilter=False, mode="mirror")
    raw_rms = magnitude(a.samples[:, anchors] - b.samples[:, anchors])
    rotation_rms = magnitude(a.samples[:, anchors] - pure_rotation)
    x += forward.u[:, None]
    y += forward.v[:, None]
    visible = ((x.min(axis=1) >= -.5) & (x.max(axis=1) <= grid.w-.5) &
               (y.min(axis=1) >= -.5) & (y.max(axis=1) <= grid.h-.5))
    fb = forward.roundtrip(reverse, grid)
    consistent = (fb < 1.2 + .1*forward.extra/grid.scale)
    # A single translation is ambiguous at near/far boundaries. During
    # flight, flag these patches as untracked rather than count their
    # changing occlusion as flicker. Report this loss separately.
    tolerance = .18 if grid.wide else .38
    matched = forward.error < np.maximum(1.6, tolerance*forward.contrast)
    good = visible & consistent & matched
    # Cubic interpolation reduces the apparent flicker of a sharp edge
    # reprojected by a fractional pixel. These samples are never exported.
    aligned = nd.map_coordinates(b.spline, (y, x), order=3, prefilter=False, mode="mirror")
    gain, bias, drift = photometric(a.samples, aligned, good if good.any() else visible)
    return Aligned(visible, good, forward.motion, fb*grid.scale, raw_rms, rotation_rms, a.samples-(gain*aligned+bias), gain*(b.samples-aligned), drift, gain)


def links(a, b, grid):
    ab = Motion(a, b, grid)
    ba = Motion(b, a, grid)
    return align(a, b, ab, ba, grid), align(b, a, ba, ab, grid)


def lag_fit(error, past, future, eligible, min_power=1.5):
    # Least-squares coefficient on the past-vs-future direction after
    # removing the symmetric blur direction. Positive means past-leaning.
    odd = zero_mean(.5*(past-future))
    even = zero_mean(.5*(past+future))
    cross = (odd*even).mean(axis=1) / ((even*even).mean(axis=1)+.01)
    odd -= cross[:, None]*even
    power = (odd*odd).mean(axis=1)
    dot = (zero_mean(error)*odd).mean(axis=1)
    keep = eligible & (power > min_power)
    if keep.sum() < 3:
        return None, keep, None
    return float(dot[keep].sum()/power[keep].sum()), keep, dot/np.maximum(power, min_power)


def statistics(i, grid, cur, prev, nxt, reference):
    visible = prev.visible
    good = prev.good if nxt is None else prev.good & nxt.good
    textured = cur.contrast >= 3.
    tracked = good & textured
    row = {"frame": i, "seconds": i/60, "visible_pct": visible.mean()*100,
           "tracked_pct": prev.good.mean()*100, "textured_pct": textured.mean()*100,
           "triple_pct": None if nxt is None else good.mean()*100,
           "tracking_loss_pct": 100*(1-prev.good.sum()/prev.visible.sum()) if prev.visible.any() else None,
           "tracked_texture_pct": None if nxt is None else tracked.mean()*100,
           "motion_px": quantile(prev.motion[visible]), "roundtrip_p90_px": quantile(prev.fb[visible], .9),
           "raw_rms": quantile(prev.raw_rms[prev.good], .9),
           "rotation_rms": quantile(prev.rotation_rms[prev.good], .9),
           "aligned_rms": quantile(magnitude(prev.change[:, grid.anchor])[prev.good], .9),
           "brightness_step": prev.drift, "gain": prev.gain,
           "detail_p90": quantile(cur.detail, .9), "contrast_p90": quantile(cur.contrast, .9),
           "detail_ratio": quantile((cur.detail/np.maximum(cur.contrast, 3.))[textured]),
           "reversal_rms": None, "reversal_p95": None, "reversal_pct_gt2": None,
           "reversal_peak": None, "local_flash_p95": None, "jump_p95": None, "jump_peak": None,
           "trail_bias": None, "trail_pct": None, "lag_reference": None, "lag_pct": None,
           "reference_rmse": None, "reference_detail_ratio": None}
    boxes = {}
    def mark(key, tile_values, mask):
        if mask.any():
            k = np.argmax(np.where(mask, tile_values, -np.inf))
            boxes[key] = grid.box(k)

    if prev.good.sum() >= max(5, .15*len(good)):
        jump = magnitude(prev.change)
        row["jump_p95"] = quantile(jump[prev.good], .95)
        row["jump_peak"] = float(jump[prev.good].max())
        mark("jump_p95", jump, prev.good)
        boxes["jump_peak"] = boxes["jump_p95"]
    if nxt is None or good.sum() < max(5, .15*len(good)):
        return row, boxes
    displacement = (prev.motion+nxt.motion)*.5
    back, ahead = zero_mean(prev.change), zero_mean(nxt.change)
    # Amount outside the interval bracketed by the two tracked neighbours.
    # A linear ramp in cloud brightness or a monotonic change contributes zero.
    reversal = np.maximum(0., .5*(np.abs(back+ahead)-np.abs(back-ahead)))
    tile_rms = magnitude(reversal)
    row["reversal_rms"] = float(np.sqrt(np.mean(tile_rms[good]**2)))
    row["reversal_p95"] = quantile(tile_rms[good], .95)
    row["reversal_pct_gt2"] = float((reversal[good] > 2.).mean()*100)
    row["reversal_peak"] = float(tile_rms[good].max())
    mark("reversal_p95", tile_rms, good)
    boxes["reversal_peak"] = boxes["reversal_p95"]
    # Separately inspect area-wide pulses removed by the tile centering.
    a, b = prev.change.mean(axis=1), nxt.change.mean(axis=1)
    local_flash = np.maximum(0., .5*(np.abs(a+b)-np.abs(a-b)))
    row["local_flash_p95"] = quantile(local_flash[good], .95)
    mark("local_flash_p95", local_flash, good)
    # A no-reference *asymmetry* indicator. A constant moving blur can
    # cancel in both aligned neighbours and is not identifiable here.
    error = (back+ahead)*.5
    bias, mask, values = lag_fit(error, prev.signal, nxt.signal, tracked & (displacement >= .75))
    row["trail_bias"] = bias
    row["trail_pct"] = mask.mean()*100
    if values is not None:
        mark("trail_bias", values, mask)
    if reference is not None:
        p, c, n = reference
        residual = cur.samples-c.samples
        lag, mask, values = lag_fit(residual, p.samples-c.samples, n.samples-c.samples,
                                    tracked & (displacement >= .25), min_power=.25)
        row["lag_reference"] = lag
        row["lag_pct"] = mask.mean()*100
        if values is not None:
            mark("lag_reference", values, mask)
        row["reference_rmse"] = float(np.sqrt(np.mean(residual[good]**2)))
        sharp = good & (c.detail > .35)
        row["reference_detail_ratio"] = quantile(cur.detail[sharp]/c.detail[sharp])
    return row, boxes



def analyze(cap, ref, grid):
    b = Frame(cap, 1, grid)
    prev = links(Frame(cap, 0, grid), b, grid)[1]
    if ref:
        ra, rb = Frame(ref, 0, grid, True), Frame(ref, 1, grid, True)
    for i in range(1, len(cap.files)-1):
        c = Frame(cap, i+1, grid)
        nxt, incoming = links(b, c, grid)
        if ref:
            rc = Frame(ref, i+1, grid, True)
        yield statistics(i, grid, b, prev, nxt, (ra, rb, rc) if ref else None)
        b, prev = c, incoming
        if ref:
            ra, rb = rb, rc
    # Include the final transition, but never invent a future sample.
    yield statistics(len(cap.files)-1, grid, b, prev, None, None)


# Robust, local ranking floors in luma codes, percentage points, or frame
# coefficients. These are review priorities, not perceptual pass/fail limits.
FLOOR = {"reversal_p95": .06, "reversal_peak": .25, "local_flash_p95": .12,
         "jump_p95": .12, "jump_peak": .5, "trail_bias": .02, "lag_reference": .025,
         "brightness_step": .18, "tracking_loss_pct": 1.5}


def review(rows, boxes, top):
    events = []
    for key, floor in FLOOR.items():
        candidates = []
        for i, row in enumerate(rows):
            v = row[key]
            if v is None:
                continue
            surrounding = [r[key] for j, r in enumerate(rows[max(0, i-15):i+16], max(0, i-15))
                           if j != i and r[key] is not None]
            median = quantile(surrounding) if surrounding else v
            mad = quantile(np.abs(np.asarray(surrounding)-median)) if surrounding else 0.
            deviation = abs(v-median) if key == "brightness_step" else v-median
            score = deviation/max(floor, 1.4826*mad)
            # Do not claim an outlier on very short clips or a low-support pose.
            flag = len(surrounding) >= 8 and bool(score >= 3.5)
            if key in ("trail_bias", "lag_reference") and v <= 0:
                continue
            if score < 0 or abs(v) < .0001:
                continue
            candidates.append(dict(kind=key, frame=row["frame"], value=v, baseline=median,
                                   local_score=score, outlier=flag, box=boxes[i].get(key),
                                   tracked_pct=row["tracked_pct"]))
        selected = []
        for event in sorted(candidates, key=lambda e: (e["outlier"], e["local_score"], e["value"]), reverse=True):
            if any(abs(event["frame"]-p["frame"]) <= 2 for p in selected):
                continue
            selected.append(event)
            if len(selected) >= top:
                break
        events.extend(selected)
    return events


def write_csv(path, items):
    if not items:
        path.write_text("", encoding="utf-8")
        return
    with path.open("w", newline="", encoding="utf-8-sig") as stream:
        writer = csv.DictWriter(stream, fieldnames=items[0].keys())
        writer.writeheader()
        writer.writerows(items)


def rounded(record):
    return {k: round(float(v), 6) if isinstance(v, (float, np.floating)) else v for k, v in record.items()}


def run(cap, ref, args):
    grid = Grid(cap, args)
    rows, boxes = zip(*analyze(cap, ref, grid))
    metrics = {}
    for key in rows[0]:
        if key in ("frame", "seconds"):
            continue
        values = [r[key] for r in rows if r[key] is not None]
        if values:
            metrics[key] = rounded(dict(n=len(values), median=quantile(values), p95=quantile(values, .95),
                                        maximum=max(values)))
    events = review(rows, boxes, args.top)
    for e in events:
        e["file"] = cap.files[e["frame"]].name
    record = dict(run=cap.directory.name, scene=cap.scene, mode=cap.mode, output=grid.output,
                  frames=len(cap.files), reference=ref.directory.name if ref else None,
                  capture=cap.run, reference_capture=ref.run if ref else None,
                  pose=cap.pose, sweep=cap.sweep, sweep_source=cap.metadata, fps=60,
                  roi_pixels=grid.roi, tile_px=grid.size*grid.scale, tiles=len(grid.cx),
                  scale=grid.scale, metrics=metrics, review=[rounded(e) for e in events])
    parent = args.out / cap.directory.name
    parent.mkdir(exist_ok=True, parents=True)
    path = parent / cap.scene
    write_csv(path.with_suffix(".csv"), [rounded(r) for r in rows])
    write_csv(parent / f"{cap.scene}-review.csv", record["review"])
    path.with_suffix(".json").write_text(json.dumps(record, ensure_ascii=False, indent=2, allow_nan=False),
                                         encoding="utf-8")
    print(path, cap.mode, len(cap.files), "frames", len(grid.cx), "tiles")
    for k in ("tracked_pct", "textured_pct", "motion_px", "raw_rms", "rotation_rms", "jump_p95",
              "aligned_rms", "reversal_p95", "reversal_pct_gt2", "detail_p90", "detail_ratio", "trail_bias",
              "lag_reference", "reference_detail_ratio"):
        if k in metrics:
            m = metrics[k]
            print(f"  {k:24} n={m['n']:4} median={m['median']:10.5f}  p95={m['p95']:10.5f}")
    marked = [f"{e['kind']}@{e['frame']:03d}" for e in events if e["outlier"]]
    print("  Review spikes:", ", ".join(marked) if marked else "none; inspect ranked peaks separately")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("runs", nargs="+", type=Path, help="Run directory or its png/ folder")
    parser.add_argument("--scene", required=True, help="e.g. cloud_pan")
    parser.add_argument("--out", type=Path, required=True, help="Output directory, separate from captures")
    parser.add_argument("--mode", choices=MODES, default="auto")
    parser.add_argument("--reference", type=Path, help="Optional same-mode, same-pose settled sequence")
    parser.add_argument("--source", type=Path, default=JAVA, help="Scene.java for auto detection")
    parser.add_argument("--roi", default="0,0,1,1", help="Fractional x0,y0,x1,y1, default full frame")
    parser.add_argument("--scale", type=int, default=2, choices=(1, 2, 3, 4))
    parser.add_argument("--tile", type=int, default=80, help="Tile side, original pixels")
    parser.add_argument("--top", type=int, default=3, help="Review peaks per metric")
    parser.add_argument("--fov", type=float, help="Vertical FOV in degrees, overrides console.log")
    parser.add_argument("--pitch", type=float, help="Starting pitch in degrees")
    parser.add_argument("--turn", type=float, nargs=2, metavar=("YAW", "PITCH"), help="Total rotation in degrees")
    args = parser.parse_args()
    if not re.fullmatch(r"[A-Za-z0-9_]+", args.scene) or args.top < 1:
        parser.error("Invalid scene name or --top")
    args.roi = [float(x) for x in args.roi.split(",")]
    if len(args.roi) != 4:
        parser.error("Expected --roi x0,y0,x1,y1")
    captures = [load_capture(d, args) for d in args.runs]
    if len({c.directory.name for c in captures}) != len(captures):
        parser.error("Input runs need unique directory names")
    ref = load_capture(args.reference, args) if args.reference else None
    for cap in captures:
        if ref:
            verify_reference(cap, ref)
        run(cap, ref, args)


if __name__ == "__main__":
    main()
