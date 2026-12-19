"""Single-threaded CPU checks for bake_cirrus.py output and cirrus.glsl math.

Usage: python tools/clouds/check_cirrus.py renderer/sky/clouds/cirrus.gz[.gz]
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
                assert np.all((averages > 40) & (averages < 184))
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
            for reach in (.01, 11., 87., 120., 239., 328., 1110., 1700., 5399., 24576.):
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
    check_fields(gzip.decompress(blob) if path.suffix == '.gz' else blob)
    check_intervals()
    check_period()
    check_phase()
