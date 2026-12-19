"""Single-threaded CPU checks for bake_cirrus.py output and cirrus.glsl math.

Usage: python tools/clouds/check_cirrus.py renderer/sky/clouds/cirrus.gz
No GPU work. Does not compile or exercise the renderer.
"""
import argparse
import gzip
import hashlib
import math
from pathlib import Path

import numpy as np


def check_fields(blob):
    assert len(blob) == 2 * 4 * (4**11 - 1) // 3
    print('SHA256', hashlib.sha256(blob).hexdigest())
    offset = 0
    for layer in range(2):
        for level in range(11):
            side = 1024 >> level
            n = 4 * side * side
            pixels = np.frombuffer(blob, offset=offset, count=n, dtype=np.uint8).reshape(side, side, 4)
            offset += n
            if not level:
                image = pixels.astype(np.float32)
                averages = image.mean(axis=(0, 1), dtype=np.float64)
                if layer == 0:
                    # Finite curved fronts leave room between adjacent trails.
                    sparse = np.mean(image[:, :, :3] < 10, axis=(0, 1))
                    assert np.all((sparse > .20) & (sparse < .80)), sparse
                    assert np.all(image[:, :, :3].max(axis=(0, 1)) > 200)
                assert np.all((averages > 28) & (averages < 184))
                # Compare the two wrap transitions to typical adjacent-pixel deltas.
                for axis in (0, 1):
                    wrap = np.abs(image.take(0, axis) - image.take(-1, axis)).mean(0)
                    interior = np.abs(np.diff(image, axis=axis)).mean((0, 1))
                    assert np.all(wrap < 2.5 * interior + .2), (layer, axis, wrap, interior)
                print('layer', layer, 'means', averages.round(2))
            else:
                ref = previous.reshape(side, 2, side, 2, 4).mean(axis=(1, 3))
                assert abs(ref - pixels).max() <= 1., (layer, level)
                assert abs(averages - pixels.mean(axis=(0, 1))).max() <= 1.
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
            field = np.frombuffer(blob, np.uint8, count=n*n*4, offset=offset)
            chain.append(field.reshape(n, n, 4).astype(np.float32) / 255.)
            offset += n*n*4
        layers.append(chain)

    def sample(layer, pos, lod):
        def lookup(level):
            tile = layers[layer][level]
            n = len(tile)
            cell = pos*n - .5
            index = np.floor(cell).astype(np.int64)
            u, v = (cell - index)[:, :, None]
            x, z = index
            p = (tile[z % n, x % n] * (1.-u) + tile[z % n, (x+1) % n] * u)
            q = (tile[(z+1) % n, x % n] * (1.-u) + tile[(z+1) % n, (x+1) % n] * u)
            return p * (1.-v) + q * v

        lo = int(lod)
        a = lookup(lo)
        return a if lod == lo else a + (lookup(lo + 1) - a) * (lod - lo)

    rng = np.random.Generator(np.random.PCG64(72394))
    x, z = rng.uniform(-3.e7, 3.e7, (2, 262144))
    local = np.stack((.8*x + .6*z, -.6*x + .8*z))
    offset_uv = np.stack((53*x, 71*z)) / 67108864.
    climate = local / 98304.
    front = sample(1, climate + offset_uv, 0.)
    region = sample(1, np.array([[6, 8], [-8, 6]]) @ climate + offset_uv, .74)
    uv = local / 16384. + .52*(front[:, 2:].T-.5) + .056*(region[:, 2:].T-.5)
    pattern = sample(0, uv, 0.)
    fine_uv = np.array([[3, -1], [1, 3]]) @ uv
    lod = math.log2(1.4*(5504.-63.)/1080./4.8)
    residual = sample(0, fine_uv, lod) - sample(0, fine_uv, 3.45)
    modulation = np.clip(1. + 1.74*(residual @ [.92, .53, .36, .04]), .06, 1.75)
    pattern[:, :3] *= modulation[:, None]
    kind = np.clip(.34 + 1.26*(front[:, 1]-.31) + .53*(region[:, 1]-.31), 0., 1.)
    cover = .642 + .46*(pattern[:, 3]-.519) + .30*(region[:, 0]-.651) + .80*(front[:, 0]-.651)
    previous = 0.
    for wet in (0., .74, 1.):
        u = kind + .42*wet*(.5-kind)
        c = np.clip(cover + .136*wet, 0., .94)
        weights = np.maximum(0., np.stack((1.-2.*u, 1.-abs(2.*u-1.), 2.*u-1.), 1))
        assert np.allclose(weights.sum(1), 1.)
        shape = np.clip((weights * pattern[:, :3]).sum(1), 0., 1.)
        tau = .84 * np.minimum(1., 2.*c**3) * shape**(1.9 - 1.8*c)
        alpha = -np.expm1(-tau)
        assert previous < alpha.mean() < .50
        assert .10 < (alpha < .02).mean() < .70
        previous = alpha.mean()
        print(f"wet {wet:.2f} mean tau {tau.mean():.4f}, zenith alpha {alpha.mean():.4f}, "
              f"alpha < 2% {(alpha < .02).mean():.2%}, alpha > 50% {(alpha > .50).mean():.2%}")


def interval(height, slope, a, b):
    dh = slope * ((b - a) / 240.)
    mid = min(1., max(0., height + slope * ((b + a) * .5 / 240.)))
    density = max(0., 6. * mid * (1. - mid) - .5 * dh * dh)
    bias = .5 * dh * (1. - 2.*mid) / max(density, 1.e-6)
    location = a + (b - a) * (.5 + bias)
    return density * (b - a) / 240., location


def check_intervals():
    # Simpson integrates both the parabolic extinction profile and its cubic
    # distance moment exactly. Each case checks independently split intervals.
    count = 0
    for origin in (-300., 63., 1000., 5383.999, 5384., 5384.001, 5420., 5504.,
                   5570., 5623.999, 5624., 5624.001, 5900., 8000., 12000.):
        h = (origin - 5384.) / 240.
        for y in (-1., -.44, -.10, -.03, -.01, -.001, 0., .001, .01, .03, .10, .44, 1.):
            for reach in (.01, 11., 87., 120., 239., 328., 1110., 1700., 5399., 24576., 64000., 102400.):
                begin, end = 0., reach
                if y:
                    a, b = sorted(((5384.-origin)/y, (5624.-origin)/y))
                    begin, end = max(a, begin), min(b, end)
                elif not 0. < h < 1.:
                    continue
                if begin >= end:
                    continue
                length = end - begin
                fade = np.clip((length * math.sqrt(1.-y*y) - 1024.) / 1664., 0., 1.)
                cut = end + (min(.5*length, 1152.) - length) * fade**2 * (3. - 2.*fade)
                total, moment = 0., 0.
                for a, b in ((begin, cut), (cut, end)):
                    if b <= a:
                        continue
                    mass, at = interval(h, y, a, b)
                    assert a <= at <= b
                    total += mass
                    moment += mass * at
                    count += 1
                t = np.array([begin, .5*(begin+end), end])
                z = h + y * t/240.
                weights = z * (1.-z) * np.array([1., 4., 1.]) * length / 240.
                assert math.isclose(total, sum(weights), abs_tol=1.e-10)
                assert math.isclose(moment, np.dot(weights, t), abs_tol=1.e-6)
                assert 0. <= 1. - math.exp(-total) <= 1.
    print(count, 'clipped and split slab intervals passed')


def check_period():
    # Every full morphology repeat is 16384 * transpose(R) * n, n integral.
    # In climate coordinates the same translation becomes B*n / 61440.
    skew = np.diag([53, 71])
    b = 10240*np.eye(2, dtype=int) + 3*skew @ np.array([[4, -3], [3, 4]])
    det = int(b[0, 0]*b[1, 1] - b[1, 0]*b[0, 1])
    least = 16384 * (61440 // math.gcd(61440, det))
    assert least > 60000000 * math.sqrt(2.)
    for c in (53, 71):
        for x in (-29999999.125, -1024.55, -16.25, .211, 29999999.75):
            for delta in (-1900, 0, 1703):
                origin = math.floor(x) + delta
                cell = (origin*c) & 0x03ffffff
                p = (np.float32(cell) + np.float32(c*(x-origin))) / np.float32(67108864.)
                assert abs(math.remainder(float(p)-x*c/67108864., 1.)) < 1.e-7
    print('joint repeat lower bound', least, 'blocks')


def check_phase():
    mu = np.linspace(-1., 1., 100001)
    phase = sum(w * (1.-g*g) / (1.+g*g-2.*mu*g)**1.5
                for w, g in ((.61, .63), (.16, .926), (.23, -.16)))
    integral = .5 * np.trapezoid(phase, mu)
    assert abs(1. - integral) < 1.e-5
    print('phase integral', round(integral, 8))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('path', type=Path)
    path = parser.parse_args().path
    blob = path.read_bytes()
    if path.suffix == '.gz':
        blob = gzip.decompress(blob)
    check_fields(blob)
    check_opacity(blob)
    check_intervals()
    check_period()
    check_phase()
