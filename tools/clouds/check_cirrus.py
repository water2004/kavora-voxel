"""Single-threaded CPU checks for bake_cirrus.py output and cirrus.glsl math.

Usage: python tools/clouds/check_cirrus.py renderer/sky/clouds/cirrus.gz
No GPU work. Does not compile or exercise the renderer.
"""

import argparse
import gzip
import hashlib
import math
import os
from pathlib import Path

os.environ["OPENBLAS_NUM_THREADS"] = "1"
os.environ["OMP_NUM_THREADS"] = "1"
os.environ["MKL_NUM_THREADS"] = "1"
os.environ["NUMEXPR_NUM_THREADS"] = "1"

import numpy as np


def check_fields(blob):
    assert len(blob) == 2 * 4 * (4**11 - 1) // 3
    print("SHA256", hashlib.sha256(blob).hexdigest())
    offset = 0
    for layer in range(2):
        previous = None
        for level in range(11):
            side = 1024 >> level
            n = 4 * side * side
            pixels = np.frombuffer(blob, offset=offset, count=n, dtype=np.uint8).reshape(
                side, side, 4
            )
            offset += n
            if not level:
                image = pixels.astype(np.float32)
                averages = image.mean(axis=(0, 1), dtype=np.float64)
                if layer == 0:
                    # A has complete, signed support for independent ice structure.
                    assert abs(averages[3] - 127.5) < 1.0
                    assert 30.0 < image[:, :, 3].std() < 62.0
                    # Both falling crystals and moist banks have finite support.
                    sparse = np.mean(image[:, :, :3] < 10, axis=(0, 1))
                    assert np.all((sparse > 0.20) & (sparse < 0.80)), sparse
                    assert np.all(image[:, :, :3].max(axis=(0, 1)) > 200)
                assert np.all((averages > 28) & (averages < 184))
                # Compare the two wrap transitions to typical adjacent-pixel deltas.
                for axis in (0, 1):
                    wrap = np.abs(image.take(0, axis) - image.take(-1, axis)).mean(0)
                    interior = np.abs(np.diff(image, axis=axis)).mean((0, 1))
                    assert np.all(wrap < 2.5 * interior + 0.2), (layer, axis, wrap, interior)
                print("layer", layer, "means", averages.round(2))
            else:
                assert previous is not None
                ref = previous.reshape(side, 2, side, 2, 4).mean(axis=(1, 3))
                assert abs(ref - pixels).max() <= 1.0, (layer, level)
                assert abs(averages - pixels.mean(axis=(0, 1))).max() <= 1.0
            previous = pixels
    assert offset == len(blob)


def check_opacity(blob):
    """Compare column distributions at the zenith. Zero wind and seed.
    Use the original camera resolution of 1080 lines, nominal 1.4 aperture.
    """
    layers = []
    offset = 0
    for _ in range(2):
        chain = []
        for level in range(11):
            n = 1024 >> level
            field = np.frombuffer(blob, np.uint8, count=n * n * 4, offset=offset)
            chain.append(field.reshape(n, n, 4).astype(np.float32) / 255.0)
            offset += n * n * 4
        layers.append(chain)

    def sample(layer, pos, lod):
        def lookup(level):
            tile = layers[layer][level]
            n = len(tile)
            cell = pos * n - 0.5
            index = np.floor(cell).astype(np.int64)
            u, v = (cell - index)[:, :, None]
            x, z = index
            p = tile[z % n, x % n] * (1.0 - u) + tile[z % n, (x + 1) % n] * u
            q = tile[(z + 1) % n, x % n] * (1.0 - u) + tile[(z + 1) % n, (x + 1) % n] * u
            return p * (1.0 - v) + q * v

        lo = int(lod)
        a = lookup(lo)
        return a if lod == lo else a + (lookup(lo + 1) - a) * (lod - lo)

    rng = np.random.Generator(np.random.PCG64(72394))
    x, z = rng.uniform(-3.0e7, 3.0e7, (2, 262144))
    local = np.stack((0.8 * x + 0.6 * z, -0.6 * x + 0.8 * z))
    offset_uv = np.stack((53 * x, 71 * z)) / 67108864.0
    climate = local / 98304.0
    front = sample(1, climate + offset_uv, 0.0)
    region = sample(1, np.array([[6, 8], [-8, 6]]) @ climate + offset_uv, 0.74)
    uv = local / 16384.0 + 0.49 * (front[:, 2:].T - 0.5) + 0.051 * (region[:, 2:].T - 0.5)
    pattern = sample(0, uv, 0.0)
    # Zenith column at zero phase. The noncentral micro taps are in
    # physical material coordinates and preserve integer phase wraps.
    material = local / 16384.0
    kind = np.clip(0.34 + 1.26 * (front[:, 1] - 0.31) + 0.53 * (region[:, 1] - 0.31), 0.0, 1.0)
    fluctuations = []
    for upper in (False, True):
        height = 5580.0 if upper else 5436.0
        footprint = 1.16 * 1.4 * (height - 63.0) / 1080.0
        p = material + np.array([[0.0], [40.0 if upper else -37.0]]) / 16384.0
        micro = 3.0 * p + np.array([[0.29], [-0.51]])
        fine = sample(0, micro, math.log2(max(1.0, footprint * 3.0 / 16.0)))[:, 3]
        contrast = 0.52 * (pattern[:, 3] - 0.5) + 0.81 * (fine - 0.5)
        micro = 7.0 * p + np.array([[0.36], [0.68]])
        fine = sample(0, micro, math.log2(max(1.0, footprint * 7.0 / 16.0)))[:, 3]
        x = np.clip((footprint - 4.0) / 8.0, 0.0, 1.0)
        contrast += 0.48 * (1.0 - x * x * (3.0 - 2.0 * x)) * (fine - 0.5)
        fluctuations.append(contrast)
    assert np.max(np.abs(np.mean(fluctuations, axis=1))) < 0.004
    previous = 0.0
    for wet in (0.0, 0.74, 1.0):
        u = kind + 0.42 * wet * (0.5 - kind)
        c = np.clip(
            0.648 + 0.42 * (region[:, 0] - 0.651) + 0.80 * (front[:, 0] - 0.651) + 0.106 * wet,
            0.0,
            0.94,
        )
        w = np.maximum(0.0, np.stack((1.0 - 2.0 * u, 1.0 - abs(2.0 * u - 1.0), 2.0 * u - 1.0), 1))
        assert np.allclose(w.sum(1), 1.0)
        gain = 0.727 * np.minimum(1.0, 2.0 * c**3)
        power = 1.9 - 1.8 * c
        upper = np.clip(pattern[:, 0] * (w @ [0.95, 0.72, 0.26]), 0.0, 1.0)
        lower = np.clip(
            pattern[:, 1] * (w @ [0.96, 0.68, 0.06]) + pattern[:, 2] * (w @ [0.02, 0.34, 1.0]),
            0.0,
            1.0,
        )
        top = gain * upper**power
        bottom = gain * lower**power
        lo = bottom * (
            1.0 + np.clip(fluctuations[0] * (1.0 - 0.46 * (w @ [0.02, 0.34, 1.0])), -0.78, 0.78)
        )
        hi = top * (1.0 + np.clip(fluctuations[1], -0.78, 0.78))
        tau = np.where(bottom < 0.00002, 0.0, lo) + np.where(top < 0.00002, 0.0, hi)
        alpha = -np.expm1(-tau)
        assert previous < alpha.mean() < 0.50
        assert 0.10 < (alpha < 0.02).mean() < 0.70
        previous = alpha.mean()
        print(
            f"wet {wet:.2f}, mean tau {tau.mean():.4f} = lower {lo.mean():.4f} + upper {hi.mean():.4f}, "
            f"alpha {alpha.mean():.4f}, alpha < 2% {(alpha < 0.02).mean():.2%}, "
            f"alpha > 50% {(alpha > 0.50).mean():.2%}, both over .05 {((lo > 0.05) & (hi > 0.05)).mean():.2%}"
        )


def intervals(camera, mu, reach, base, depth):
    k = np.maximum(1.0e-12, 0.5 * (1.0 - mu * mu) / 6371000.0)

    def roots(dy):
        det = mu * mu + 4.0 * k * dy
        q = -0.5 * (mu + np.copysign(np.sqrt(np.maximum(0.0, det)), mu))
        a = q / k
        b = -dy / np.where(abs(q) < 1.0e-20, 1.0, q)
        return np.where(det <= 0.0, -0.5 * mu / k, np.minimum(a, b)), np.where(
            det <= 0.0, -0.5 * mu / k, np.maximum(a, b)
        )

    c, d = roots(base - camera)
    a, b = roots(base + depth - camera)
    edges = np.stack((a, c, d, b))
    return np.clip(edges, 0.0, reach), k


def check_intervals():
    rng = np.random.Generator(np.random.PCG64(183233))
    count = 65536
    mu = rng.uniform(-1.0, 1.0, count)
    mu[: count // 2] *= 0.028
    mu[:50] = 0.0
    mu[50:100] = 1.0
    mu[100:150] = -1.0
    camera = rng.uniform(-384.0, 11000.0, count)
    camera[: count // 2] = rng.uniform(4940.0, 5900.0, count // 2)
    reach = np.minimum(102400.0, rng.uniform(0.0, 172000.0, count))
    nodes, weights = np.polynomial.legendre.leggauss(4)
    reference, weights8 = np.polynomial.legendre.leggauss(8)
    n = 0
    relative = []
    errors = []
    for base, depth in ((5320.0, 232.0), (5468.0, 224.0)):
        edge, k = intervals(camera, mu, reach, base, depth)
        assert np.all(np.diff(edge, axis=0) >= -1.0e-7)
        for j in (0, 2):
            a, b = edge[j], edge[j + 1]
            ds = b - a
            valid = ds > 0.001
            n += int(valid.sum())

            def integrate(x, w):
                u = 0.5 * (x[:, None] + 1.0)
                t = a + u * ds
                h = (camera - base + t * (mu + k * t)) / depth
                assert np.max(h[:, valid]) < 1.0 + 1.0e-7
                assert np.min(h[:, valid]) > -1.0e-7
                q = (np.clip(h * (1.0 - h), 0.0, 0.25)) ** 3
                total = w @ q
                at = a + ds * (w @ (u * q)) / np.maximum(total, 1.0e-15)
                return 70.0 * ds * total / depth, at

            m, t = integrate(nodes, weights)
            r, s = integrate(reference, weights8)
            assert np.all((a - 1.0e-7 <= t) & (t <= b + 1.0e-7))
            active = (r > 0.005) & valid
            relative.append(np.abs(m[active] / r[active] - 1.0))
            errors.append(np.abs(np.exp(-0.18 * m[active]) - np.exp(-0.18 * r[active])))
            # Independent interval membership checks measure both missing
            # and spurious intervals for near-horizon and clipped rays.
        for _ in range(8):
            t = reach * rng.random(count)
            y = camera + t * (mu + k * t)
            membership = ((t > edge[0]) & (t < edge[1])) | ((t > edge[2]) & (t < edge[3]))
            assert np.all(membership == ((base < y) & (y < base + depth)))
    print(
        "valid curved segments",
        n,
        "relative mass error P95/P99/max",
        np.percentile(np.concatenate(relative), [95, 99, 100]).round(7),
    )
    print(
        "alpha error at column .18 P95/P99/max",
        np.percentile(np.concatenate(errors), [95, 99, 100]).round(7),
    )
    h = np.linspace(0.0, 1.0, 256)
    r = 1.0 - h
    f = 35.0 + r * (-84.0 + r * (70.0 - 20.0 * r))
    a = h + 0.5 * r * (1.0 + nodes[:, None])
    q = (a * (1.0 - a)) ** 3
    assert np.allclose(r**4 * f, 70.0 * r * (weights @ q), atol=1.0e-11)
    z = 0.5 + 17.5 * h**4 / f
    assert np.allclose(z * r**4 * f, 70.0 * r * (weights @ (q * a)), atol=1.0e-11)
    print("light mass and centroid passed")


def check_period():
    # Every full morphology repeat is 16384 * transpose(R) * n, n integral.
    # In climate coordinates the same translation becomes B*n / 61440.
    skew = np.diag([53, 71])
    b = 10240 * np.eye(2, dtype=int) + 3 * skew @ np.array([[4, -3], [3, 4]])
    det = int(b[0, 0] * b[1, 1] - b[1, 0] * b[0, 1])
    least = 16384 * (61440 // math.gcd(61440, det))
    assert least > 60000000 * math.sqrt(2.0)
    for c in (53, 71):
        for x in (-29999999.125, -1024.55, -16.25, 0.211, 29999999.75):
            for delta in (-1900, 0, 1703):
                origin = math.floor(x) + delta
                cell = (origin * c) & 0x03FFFFFF
                p = (np.float32(cell) + np.float32(c * (x - origin))) / np.float32(67108864.0)
                assert abs(math.remainder(float(p) - x * c / 67108864.0, 1.0)) < 1.0e-7
    print("joint repeat lower bound", least, "blocks")


def check_phase():
    mu = np.linspace(-1.0, 1.0, 100001)
    phase = sum(
        w * (1.0 - g * g) / (1.0 + g * g - 2.0 * mu * g) ** 1.5
        for w, g in ((0.53, 0.62), (0.13, 0.912), (0.34, -0.20))
    )
    integral = 0.5 * np.trapezoid(phase, mu)
    assert abs(1.0 - integral) < 1.0e-5
    print("phase integral", round(integral, 8))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("path", type=Path)
    path = parser.parse_args().path
    blob = path.read_bytes()
    if path.suffix == ".gz":
        blob = gzip.decompress(blob)
    check_fields(blob)
    check_opacity(blob)
    check_intervals()
    check_period()
    check_phase()
