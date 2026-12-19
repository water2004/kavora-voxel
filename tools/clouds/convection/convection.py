"""Evolve moist convective systems off-line and export isotropic 128³ source fields.

The liquid and velocity arrays use Y,Z,X axes. One velocity unit is one voxel
per step. Distances in the asset are in metres, treating a block as one metre.
Water, thermal energy and simulated time use relative units.
"""

import argparse
import json
import sys
import ctypes as ct
from dataclasses import dataclass
from pathlib import Path
import time

import numpy as np
from scipy import fft, ndimage as nd

from front import Front, Thermals

N = 128


def open_solver(path):
    """Open the CPU kernels from flow.cpp. All state is managed by NumPy."""
    flow = ct.CDLL(str(path.resolve(strict=True)))
    if flow.cloud_flow_abi() != 5:
        raise RuntimeError("flow.cpp and wrapper have different ABIs")
    array = np.ctypeslib.ndpointer(dtype=np.float32, flags=("C_CONTIGUOUS", "ALIGNED"))
    flow.force.argtypes = [ct.c_int, *([array] * 3), *([ct.c_float] * 10), ct.c_int, ct.c_float]
    flow.advect.argtypes = [ct.c_int, *([array] * 3), *([ct.c_float] * 7), ct.c_int, ct.c_float]
    flow.force.restype = flow.advect.restype = None
    return flow


@dataclass(frozen=True)
class System:
    index: int
    name: str
    family: int
    pitch: float
    duration: int
    cap: float
    inversion: float
    wind: float
    heat: float
    shear: float
    turn: float
    feeds: list  # x, z, radial size, starting fraction, relative forcing
    fade_steps: float = 0.0
    bed_spread: float = 1.4
    flank: float = 0.0
    mixing: float = 0.0
    outflow: float = 0.0
    sustain: float = 1.0
    parcel: float = 0.0
    detrain: float = 0.0
    jet_depth: float = 0.0


def load_systems():
    path = Path(__file__).with_name("soundings.json")
    systems = [System(**obj) for obj in json.loads(path.read_text(encoding="utf-8"))]
    if [s.index for s in systems] != list(range(32)):
        raise ValueError("soundings must contain one entry per atlas tile in index order")
    for system in systems:
        if (
            system.index // 8 != system.family
            or not 0 < system.shear < 1
            or not 21 <= system.cap <= N - 10
            or system.duration < 8
            or system.pitch <= 0
            or not 0 <= system.flank <= 1
            or not 0 <= system.mixing <= 2
            or not 0 <= system.outflow <= 3
            or not 0 < system.sustain <= 1.0
            or not 0 <= system.parcel <= 2.0
            or not 0 <= system.detrain <= 1.0
            or (system.jet_depth != 0 and not 8 <= system.jet_depth < system.cap - 12)
            or (system.mixing == 0 and (system.detrain or system.parcel))
            or (system.mixing == 0) != (system.outflow == 0)
            or not 0 <= system.bed_spread <= 4.0
            or not 0 <= system.fade_steps < system.duration
        ):
            raise ValueError(f"invalid atmospheric profile {system.name}")
        if not system.feeds or min(f[3] for f in system.feeds) != 0:
            raise ValueError(f"missing initial feed for {system.name}")
        for x, z, radius, start, power in system.feeds:
            if (
                max(abs(x), abs(z)) + radius * 1.9 >= N / 2
                or not 0 <= start < 1
                or power <= 0
                or radius <= 0
            ):
                raise ValueError(f"invalid emitter for {system.name}")
    return systems


SYSTEMS = load_systems()


def ramp(lo, hi, val):
    a = np.clip((val - lo) / (hi - lo), 0, 1)
    return a * a * (3 - 2 * a)


def noise(rng, count, shape):
    count = np.broadcast_to(count, len(shape))
    src = rng.standard_normal(tuple(count), dtype=np.float32)
    return nd.zoom(src, np.asarray(shape) / count, order=1, mode="reflect")


def emitter(rng, groups, system, x, z, radius, birth, power):
    bed = 14.0 + rng.uniform(-system.bed_spread, system.bed_spread)
    angle = rng.uniform(-np.pi, np.pi)
    sx, sz = np.cos(angle), np.sin(angle)
    stretch = rng.uniform(0.84, 1.3)
    x, z = x + N / 2, z + N / 2
    ys = slice(5, 23)

    def region(c):
        return slice(max(0, int(c - radius * 1.9)), min(N, int(c + radius * 1.9) + 1))

    box = ys, region(z), region(x)
    dy, dz, dx = (
        np.arange(s.start, s.stop, dtype=np.float32) - c for s, c in zip(box, [bed, z, x])
    )
    dy, dz, dx = dy[:, None, None], dz[None, :, None], dx[None, None, :]
    dist = (
        (dx * sx + dz * sz) ** 2 * stretch + (dx * sz - dz * sx) ** 2 / stretch
    ) / radius**2 + (dy / 4.2) ** 2
    dist += 0.21 * noise(rng, (4, 6, 6), dist.shape)
    pocket = ramp(1.78, -0.03, dist).astype(np.float32)
    period = rng.uniform(7.5, 16.0)
    phase = rng.uniform(-0.92, 0.92)
    groups.append((box, pocket, birth * system.duration, power, phase, period))


def sources(rng, system):
    groups = []
    for x, z, radius, birth, power in system.feeds:
        emitter(rng, groups, system, x, z, radius, birth, power)
        number = 5 if power > 0.86 else 3
        offset = rng.uniform(-np.pi, np.pi)
        for j in range(number):
            angle = offset + j * 2.4 + rng.uniform(-0.49, 0.49)
            spread = radius * rng.uniform(0.86, 1.86)
            delay = rng.uniform(0.08, 0.73) * (1.0 - birth)
            emitter(
                rng,
                groups,
                system,
                x + np.cos(angle) * spread,
                z + np.sin(angle) * spread,
                rng.uniform(3.1, 5.3),
                birth + delay,
                power * rng.uniform(0.68, 1.04),
            )
    return groups


def inject(state, groups, frame, system):
    for region, pocket, start, power, phase, period in groups:
        elapsed = frame - start
        if elapsed < 0:
            continue
        wave = 0.72 + 0.28 * np.cos(elapsed * 2 * np.pi / period + phase)
        prime = 0.76 + 0.22 * ramp(2.0, 0.0, elapsed)
        pulse = pocket * np.float32(power * (prime * wave + 0.17))
        if system.fade_steps:
            # Older thermals detach from the surface first. Late feeder pockets
            # can still condense under the updraft as it stops being replenished.
            remaining = system.duration - frame
            life = min(
                system.fade_steps * (0.92 + 0.34 * np.sin(phase)),
                0.41 * (system.duration - start),
            )
            pulse *= np.float32(ramp(0.0, max(1.0, life), remaining))
        block = state[region]
        block[..., 3] = np.maximum(block[..., 3], 1.56 * pulse)
        block[..., 4] = np.maximum(block[..., 4], 1.17 * pulse)
        block[..., 1] += pulse * (0.92 - 0.53 * block[..., 1])


def thermal_bursts(rng, state, system):
    # Rising saturated pockets near the plume edge condense intermittently.
    # Prefer sites on flanks, which can spread laterally into the dry air.
    coarse = state[21 : int(system.cap - 2) : 3, 4:-4:3, 4:-4:3]
    liquid = coarse[..., 5]
    vy = coarse[..., 1]
    flank = system.flank
    mask = (liquid > 0.09 - 0.025 * flank) & (liquid < 0.54 - 0.18 * flank) & (vy > 0.26)
    sites = np.stack(np.nonzero(mask), axis=-1)
    if len(sites) < 3:
        return
    # Existing condensate at warmer rising margins drives small daughter thermals.
    rank = rng.exponential(size=len(sites)) / (vy[mask] + 0.1)
    if flank:
        rank /= 1.0 + flank * sites[:, 0] / 7.0
    active = []
    for rel in sites[rank.argsort()]:
        center = rel * 3 + np.array([21, 4, 4])
        if any(np.linalg.norm(center - last) < 10.0 - 3.0 * flank for last in active):
            continue
        active.append(center)
        radius = rng.uniform(3.5 - 1.0 * flank, 6.8 - 2.1 * flank)
        size = int(radius * 1.6)
        region = tuple(slice(max(0, i - size), min(N, i + size + 1)) for i in center)
        local = state[region]
        y, z, x = np.ogrid[region]
        d = (y - center[0]) ** 2 + (z - center[1]) ** 2 + (x - center[2]) ** 2
        pulse = ramp(1.95, 0.0, d / (radius * radius)) * ramp(0.04, 0.34, local[..., 5])
        pulse *= 1.0 + 0.72 * flank
        local[..., 4] += pulse * 0.42
        local[..., 1] += pulse * 0.48
        if len(active) >= min(30 + int(22 * flank), 4 + len(sites) // int(18 - flank * 7)):
            break


def trajectory_point(state, step):
    """Dimensionless summaries only. Retain the physical shape in the final export."""
    liquid = state[..., 5]
    wet = liquid > 0.065
    if not wet.any():
        return dict(step=step, wet=0)
    box = nd.find_objects(wet.astype(np.uint8))[0]
    bounds = [[s.start for s in box], [s.stop for s in box]]
    mass = float(liquid.sum(dtype=np.float64))
    center = []
    for axis in range(3):
        profile = np.moveaxis(liquid, axis, 0).sum(axis=(1, 2), dtype=np.float64)
        center.append(round(float(profile @ np.arange(N) / mass), 3))
    return dict(
        step=step,
        wet=int(wet.sum()),
        bounds=bounds,
        center_yzx=center,
        water=round(mass, 3),
        peak_lift=round(float(state[..., 1].max()), 3),
    )


def simulate(flow, index, trace=None):
    started = time.monotonic()
    config = SYSTEMS[index]
    rng = np.random.default_rng(37591 + 1099 * index)
    state = np.zeros((N, N, N, 8), np.float32)
    temp = np.empty_like(state)
    vort = np.zeros((N, N, N, 4), np.float32)
    div = np.empty((N, N, N), np.float32)
    for i in range(3):
        state[..., i] = 0.51 * noise(rng, 17, div.shape) + 0.23 * noise(rng, 38, div.shape)
    vents = Front(rng, config, N) if config.mixing else sources(rng, config)
    bubbles = Thermals(rng, config) if config.parcel else None
    momentum = int(config.parcel > 0 or config.detrain > 0)
    # Eigenvalues of the seven-point Neumann pressure operator. Suppress
    # the zero mode to give the potential a unique mean.
    k = 2 * (np.cos(np.arange(N, dtype=np.float32) * np.pi / N) - 1)
    inverse = k[:, None, None] + k[None, :, None] + k[None, None, :]
    inverse[0, 0, 0] = 1
    np.reciprocal(inverse, out=inverse)
    inverse[0, 0, 0] = 0
    for t in range(config.duration):
        if config.mixing:
            vents.inject(state, t)
        else:
            inject(state, vents, t, config)
        if bubbles:
            bubbles.step(state, t)
        elif t > 7 and t % 3 == 0:
            thermal_bursts(rng, state, config)
        flow.force(
            N,
            state,
            div,
            vort,
            config.cap,
            config.inversion,
            config.wind,
            config.heat,
            0.272 + 0.047 * config.flank,
            config.mixing,
            config.shear,
            config.turn,
            config.outflow,
            config.detrain,
            momentum,
            config.jet_depth,
        )
        kspace = fft.dctn(div, overwrite_x=True, workers=1)
        kspace *= inverse
        p = fft.idctn(kspace, overwrite_x=True, workers=1)
        flow.advect(
            N,
            state,
            p,
            temp,
            config.wind,
            config.cap,
            config.shear,
            config.turn,
            config.mixing,
            config.outflow,
            config.detrain,
            momentum,
            config.jet_depth,
        )
        if trace is not None and ((t + 1) % 2 == 0 or t + 1 == config.duration):
            trace.append(trajectory_point(state, t + 1))

    liquid = state[..., 5].copy()
    velocity_y = state[..., 1].copy()
    if not np.isfinite(state).all():
        raise ArithmeticError("non-finite flow")
    del state, temp, vort, div, kspace, inverse, p
    # Preserve solver-space quantities. No individual axis is rescaled.
    occupied = nd.find_objects((liquid > 0.065).astype(np.uint8))
    if not occupied:
        raise ValueError(f"empty cloud {index}")
    box = occupied[0]
    bounds = np.array([[s.start for s in box], [s.stop for s in box]], np.int32)
    extent = (bounds[1] - bounds[0])[[2, 0, 1]] * config.pitch
    if np.any(bounds[0] == 0) or np.any(bounds[1] == N):
        raise ValueError(f"cloud {index} touches CFD walls, bounds {bounds.tolist()}")
    print(
        index,
        bounds.tolist(),
        extent.tolist(),
        round(time.monotonic() - started, 1),
        "s",
        flush=True,
    )
    return dict(
        liquid=liquid,
        velocity_y=velocity_y,
        bounds_yzx=bounds,
        extent_xyz_m=extent.astype(np.float32),
        voxel_size_m=np.float32(config.pitch),
        family=np.int32(config.family),
        source_timestep=np.int32(config.duration),
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("library", type=Path, help="local library built from flow.cpp")
    parser.add_argument("output", type=Path)
    parser.add_argument("--index", nargs="+", type=int, choices=range(len(SYSTEMS)))
    parser.add_argument("--trace", action="store_true", help="save evolution summaries")
    parser.add_argument("--idle", action="store_true", help="use low-priority CPU scheduling")
    args = parser.parse_args()
    if args.idle:
        if sys.platform == "win32":
            if not ct.windll.kernel32.SetPriorityClass(ct.c_void_p(-1), 0x40):
                raise RuntimeError("could not apply idle process priority")
        else:
            import os

            os.nice(12)
    solver = open_solver(args.library)
    args.output.mkdir(parents=True, exist_ok=True)
    for index in args.index or range(len(SYSTEMS)):
        trace = [] if args.trace else None
        np.savez(args.output / f"{index}.npz", **simulate(solver, index, trace))
        if trace is not None:
            (args.output / f"{index}.json").write_text(
                json.dumps(trace, indent=2), encoding="utf-8"
            )


if __name__ == "__main__":
    main()
