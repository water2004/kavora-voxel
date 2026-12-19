"""Boundary-layer forcing for clouds fed by converging, pulsed moist thermals.

All rates are relative. This is a model of heat and vapour flux into the
lowest part of the solver. It never writes the liquid field.
"""

import numpy as np
from scipy import ndimage as nd


def envelope(lo, hi, x):
    t = np.clip((x - lo) / (hi - lo), 0, 1)
    return t * t * (3 - 2 * t)


def smooth(rng, width, shape):
    src = rng.standard_normal((width, width), dtype=np.float32)
    return nd.zoom(src, np.asarray(shape) / width, order=1, mode="reflect")


class Front:
    def __init__(self, rng, system, n):
        self.duration = system.duration
        self.sustain = system.sustain
        self.fade_steps = system.fade_steps
        self.pulses = []
        shape = (n, n)
        self.bottom = slice(6, 23)
        z, x = np.indices(shape, dtype=np.float32) - n / 2
        y = np.arange(self.bottom.start, self.bottom.stop, dtype=np.float32)[:, None, None]
        # A common, gently undulating lifting level with spatially varying inflow.
        bed = 14 + system.bed_spread * (
            0.48 * smooth(rng, 7, shape) + 0.14 * smooth(rng, 26, shape)
        )
        bed = np.clip(bed, 11.5, 16.5)
        buoyancy = 0.12 * smooth(rng, 13, shape) + 0.063 * smooth(rng, 44, shape)
        humidity = np.zeros(shape, np.float32)
        for cx, cz, radius, start, power in system.feeds:
            dx = x - cx
            dz = z - cz
            influence = (dx * dx + dz * dz) / (radius * radius)
            humidity += envelope(6.76, 0.0, influence) * (0.65 + 0.35 * power)
            tick = start * system.duration
            axis = rng.uniform(-np.pi, np.pi)
            # The strongest site starts with an early broad burst. Later
            # bursts migrate to the sides as dry air enters the older plume.
            phase = 0
            while tick < system.duration - 2:
                direction = axis + 2.40 * phase + rng.uniform(-0.42, 0.42)
                offset = radius * (0.0 if not phase else rng.uniform(0.48, 1.42))
                sustained = system.detrain * envelope(0.91, 1.06, power)
                offset *= 1.0 - 0.52 * sustained
                life = rng.uniform(7.0, 11.5) * (1.05 if not phase else 0.95)
                # Longer impulses at a storm's main inflow keep replenishing the
                # core while neighbouring impulses start their own turnover.
                life *= 1.0 + sustained * (0.63 if phase == 0 else 0.28)
                size = radius * (1.0 if not phase else rng.uniform(0.72, 1.08))
                # Feeders weaken after the cold outflow reaches the source.
                scale = power * (1.0 if not phase else rng.uniform(0.85, 1.08))
                scale *= self.sustain ** (phase * 0.72)
                self.add(
                    rng,
                    tick,
                    life,
                    dx - offset * np.cos(direction),
                    dz - offset * np.sin(direction),
                    y,
                    bed,
                    size,
                    scale,
                    buoyancy,
                )
                if phase < 3 and power > 0.74:
                    # An independent satellite pulse shares low-level moisture,
                    # with no source of water above the lifting zone.
                    side = direction + rng.choice((-1, 1)) * rng.uniform(0.67, 1.52)
                    offset = radius * rng.uniform(1.1, 1.75)
                    when = tick + life * rng.uniform(0.32, 0.94)
                    self.add(
                        rng,
                        when,
                        life * 0.86,
                        dx - offset * np.cos(side),
                        dz - offset * np.sin(side),
                        y,
                        bed,
                        radius * rng.uniform(0.53, 0.86),
                        scale * rng.uniform(0.77, 1.02),
                        buoyancy,
                    )
                tick += life * rng.uniform(0.89, 1.16) * (1.0 - 0.23 * sustained)
                phase += 1
        humidity = np.clip(humidity + buoyancy, 0, 1)
        layer = envelope(1.66, 0.03, ((y - bed) / 4.15) ** 2)
        self.vapour = layer * envelope(0.05, 1.00, humidity) * (self.sustain**0.63)
        self.energy = self.vapour * (0.118 + buoyancy)
        dz, dx = np.gradient(nd.gaussian_filter(humidity, 1.6))
        self.convergence = self.sustain * layer * dx, self.sustain * layer * dz
        self.life = np.clip(0.85 + 1.25 * buoyancy, 0.25, 1.4) * self.fade_steps

    def add(self, rng, start, duration, dx, dz, y, bed, radius, power, perturbation):
        if start >= self.duration - 2:
            return
        angle = rng.uniform(-np.pi, np.pi)
        cs, sn = np.cos(angle), np.sin(angle)
        ratio = rng.uniform(0.62, 1.42)
        r2 = ((dx * cs + dz * sn) ** 2 * ratio + (dx * sn - dz * cs) ** 2 / ratio) / radius**2
        support = nd.find_objects((r2 < 2.2).astype(np.uint8))
        if not support:
            return
        rect = support[0]
        offset = rng.uniform(-0.7, 0.7)
        dist = r2[rect] + ((y - bed[rect] - offset) / 4.6) ** 2
        pocket = envelope(1.97, -0.06, dist + perturbation[rect])
        self.pulses.append(
            ((self.bottom, *rect), pocket.astype(np.float32), start, duration, power)
        )

    def inject(self, state, tick):
        left = self.duration - tick
        active = envelope(0, np.maximum(1, self.life), left)
        surface = state[self.bottom]
        # A weak, broad moisture source supplies a shared base. Net vertical
        # motion comes from the projection and the buoyancy of each parcel.
        surface[..., 3] = np.maximum(surface[..., 3], 0.745 * active * self.vapour)
        surface[..., 4] = np.maximum(surface[..., 4], active * self.energy)
        surface[..., 0] += 0.26 * active * self.convergence[0]
        surface[..., 2] += 0.26 * active * self.convergence[1]
        for region, pocket, start, period, power in self.pulses:
            age = (tick - start) / period
            if not 0 <= age < 1:
                continue
            strength = power * envelope(-0.19, 0.21, age) * envelope(1.0, 0.59, age)
            strength *= envelope(0.0, max(1.0, self.fade_steps * 0.67), left)
            local = state[region]
            pulse = pocket * np.float32(strength)
            local[..., 3] = np.maximum(local[..., 3], 1.64 * pulse)
            local[..., 4] = np.maximum(local[..., 4], 1.13 * pulse)
            local[..., 1] += pulse * (0.96 - 0.53 * local[..., 1])


class Thermals:
    """Short-lived buoyant fluctuations following an existing humid boundary."""

    def __init__(self, rng, system):
        self.rng = rng
        self.system = system
        self.active = []

    def spawn(self, state):
        # A rising edge between dense liquid and cooler dry air is a candidate
        # for intermittent convection. Very fast, dense cores are not forced.
        coarse = state[21 : int(self.system.cap - 1) : 3, 5:-5:3, 5:-5:3]
        if min(coarse.shape[:3]) < 3:
            return
        liquid = coarse[..., 5]
        speed = coarse[..., 1]
        gradient = np.sqrt(sum(g * g for g in np.gradient(liquid)))
        use = (
            (speed > 0.24)
            & (speed < 2.65)
            & (liquid > 0.08)
            & (liquid < 0.55)
            & (gradient > 0.075)
        )
        sites = np.stack(np.nonzero(use), axis=-1)
        if len(sites) < 3:
            return
        rank = self.rng.exponential(size=len(sites)) / ((0.2 + speed[use]) * gradient[use])
        quota = min(32, 2 + len(sites) // 17)
        occupied = [entry[0] for entry in self.active]
        for index in rank.argsort()[:128]:
            center = np.float64(sites[index] * 3 + np.array([21, 5, 5]))
            if any(((center - last) ** 2).sum() < 74.0 for last in occupied):
                continue
            radius = self.rng.uniform(3.8, 7.35)
            duration = self.rng.integers(3, 6)
            gain = self.rng.uniform(0.8, 1.18)
            self.active.append((center, radius, 0, duration, gain))
            occupied.append(center)
            quota -= 1
            if not quota:
                break

    def drift(self, y):
        s = self.system
        low = envelope(s.shear * s.cap, s.cap, y)
        if s.jet_depth:
            jet = envelope(s.cap - s.jet_depth, s.cap - 0.16 * s.jet_depth, y)
        else:
            jet = envelope(0.71 * s.cap, s.cap, y)
        return np.array([0.0, s.turn * low, s.wind * (0.035 + 0.48 * low) + s.outflow * jet])

    def step(self, state, tick):
        if tick <= 7:
            return
        if tick % 3 == 0:
            self.spawn(state)
        n = len(state)
        next_active = []
        for center, radius, age, life, gain in self.active:
            location = np.rint(center).astype(int)
            if np.any(location < 2) or np.any(location >= n - 2):
                continue
            parcel = state[tuple(location)]
            if parcel[5] < 0.02 or parcel[1] < -0.1:
                continue
            velocity = parcel[[1, 2, 0]] + self.drift(center[0])
            margin = int(1.5 * radius)
            box = tuple(slice(max(0, x - margin), min(n, x + margin + 1)) for x in location)
            local = state[box]
            y, z, x = np.ogrid[box]
            r2 = (y - center[0]) ** 2 + (z - center[1]) ** 2 + (x - center[2]) ** 2
            taper = np.sin(np.pi * (age + 0.5) / life)
            taper *= envelope(self.system.cap + 1, self.system.cap - 11, center[0])
            if self.system.jet_depth:
                depth = self.system.jet_depth
                cold = envelope(
                    self.system.cap - depth, self.system.cap - 0.32 * depth, center[0]
                )
            else:
                cold = envelope(self.system.cap - 21, self.system.cap - 7, center[0])
            taper *= 1.0 - self.system.detrain * cold
            # Unresolved heat transport at a saturated edge, with limited
            # impulse. No writes to either vapour or liquid. Pressure projection
            # converts the local lift into an expanding and overturning front.
            pulse = envelope(1.83, 0.0, r2 / radius**2) * envelope(0.045, 0.27, local[..., 5])
            pulse *= taper * gain * self.system.parcel
            local[..., 4] += pulse * 0.34
            local[..., 1] += pulse * 0.43
            if age + 1 < life:
                next_active.append((center + velocity, radius, age + 1, life, gain))
        self.active = next_active
