"""CPU properties for the cloud clipmap, compressed clearance and optical batches.

Run from the checkout: python tools/clouds/check_bounds.py --seed 2023
The binary32 model uses storage order X, Z, height. This tests the math
on the CPU, without shaders, game assets or third-party packages.
"""

import argparse
from ctypes import c_float
from math import ceil, cos, expm1, floor, hypot, inf, log1p, log2, sin, sqrt, tau
from pathlib import Path
from random import Random
import json
import re


def f(x):
    return c_float(x).value


def constants(root):
    def read(path):
        return (root / path).read_text(encoding="utf-8")

    def numbers(text, pattern):
        match = re.search(pattern, text)
        assert match, f"Review CPU model against source pattern {pattern}"
        return tuple(map(float, match[1].split(",")))

    global PITCH, JOIN, END, CAP, SHRINK, BASE, EXTENT, BATCH, JOIN_PAD, STEP_PAD, WIND, MASK
    global SETTLE, VERTICAL_LIMIT, OPT_PAD
    java = read("src/shaderShared/java/dev/voxel/vk/CloudClipmap.java")
    grid = read("renderer/programs/cloud_grid.glsl")
    frame = read("renderer/programs/frame.glsl")
    ray = re.sub(r"\s+", "", read("renderer/programs/cloud_ray.glsl"))
    state = re.sub(r"\s+", "", read("src/shaderShared/java/dev/voxel/vk/FrameState.java"))
    develop = re.sub(r"\s+", "", read("renderer/programs/volume/cloud_develop.comp"))
    material = read("renderer/programs/cloud_material.glsl")
    light = read("renderer/programs/volume/cloud_light.comp")
    distance = read("renderer/programs/volume/cloud_distance.comp")
    PITCH = tuple(map(int, numbers(java, r"PITCH\s*=\s*\{([^}]+)")))
    JOIN = numbers(grid, r"CLOUD_JOIN\s*=\s*vec4\(([^)]+)")
    END = numbers(grid, r"CLOUD_END\s*=\s*vec4\(([^)]+)")
    BASE, = numbers(frame, r"CLOUD_BASE\s*=\s*([\d.]+)")
    EXTENT, = numbers(frame, r"CLOUD_EXTENT\s*=\s*([\d.]+)")
    SHRINK, = numbers(material, r"halfSize\s*=\s*distance\s*-\s*([\d.]+)")
    JOIN_PAD, = numbers(ray, r"join=CLOUD_JOIN\[cascade\]-([\d.]+)")
    WIND = tuple(map(float, re.search(r"clouds\.write\(v,dst,fresh,x-([\d.]+)\*time,z-([\d.]+)\*time", state).groups()))
    MASK, = numbers(develop, r"field\.r>=([\d.]+)/255\.")
    SETTLE = int(re.search(r'settle=v\.get\("clouds"\)!=0\?(\d+):', state)[1])
    VERTICAL_LIMIT, = numbers(ray, r"scale=min\(scale,\(([\d.]+)-foot\*abs\(d\.y\)")
    STEP_PAD, = numbers(ray, r"safe=clear-([\d.]+)")
    assert "smoothstep(200.,250.,t)" in ray and "safe-=(bound-phase)*width" in ray
    assert "if(d.y!=0.)" in ray and "heightCell(p.y)" in ray
    assert "clear>2.*width" in ray and "t+=max(ds,skip)" in ray and "ceil(log2(" in ray
    BATCH = int(re.search(r"slice\s*=\s*\((\d+)\s*\*\s*frameNumber", light)[1])
    OPT_PAD, = numbers(light, r"nearBox=max\(vec2\(0\.\),a-([\d.]+)")
    assert "opticalSupport(local+cloudWindow[level].zw,level)" in light
    assert "a+"+str(OPT_PAD) in light and 6. <= OPT_PAD < 7.
    CAP = int(re.search(r"CAP\s*=\s*(\d+)", distance)[1])
    assert len(PITCH) == len(JOIN) == len(END) == 4 and 0 < CAP <= 32
    assert re.search(r"ALIGN\s*=\s*8;", java) and re.search(r"SIDE\s*=\s*256;", java)
    work = {p["name"]: p.get("work") for p in json.loads(read("renderer/graph/passes.json"))}
    assert work["cloud_distant"] == ["64", "64", "2"]
    assert work["cloud_horizon"] == work["cloud_ground"] == ["64", "64"]
    assert "109000.*invH" in ray and "CLOUD_JOIN.w*invH" in ray
    assert work["cloud_light"] == ["16", "16", "4"]
    assert work["cloud_develop"] == ["32", "32", "64"]
    assert work["cloud_distance_y"] == ["8", "8", "4"]
    assert work["cloud_distance_x"] == work["cloud_distance_z"] == ["8", "8", "128"]
    assert height(128) == BASE + EXTENT
    for i, pitch in enumerate(PITCH):
        # Reserve four cells of snapping error and the bilinear footprint.
        assert (END[i-1] if i else 0) < JOIN[i] < END[i] < (128-4-.5)*pitch
    assert max(abs(cell(height_f(i/32))-i/32) for i in range(4097)) < .00003


def height(k):
    return BASE + k*(12 + .09375*k)


def height_f(k):
    return f(BASE + f(k*f(12 + f(.09375*k))))


def cell(h):
    y = max(0, f(h-BASE))
    return f(2*y / f(12 + f(sqrt(f(144 + f(.375*y))))))


def snap(p, pitch):
    center = 8*floor(p/(8*pitch) + .5)
    return center, f(p-center*pitch)


def compressed_distance(rng):
    """Compare shader bit scans and separable R8 filters with a toroidal L-infinity oracle."""
    codes = [f(i/255) for i in range(256)]
    assert all(round(f(255*x)) == i for i, x in enumerate(codes))
    for mass in codes:
        for growth in codes:
            value = f(mass*growth)
            if round(255*value):
                assert value >= f(MASK/255)
    occupied = [(0, 63, 31), (63, 0, 0), (0, 63, 0), (32, 32, 16)]
    occupied += [(rng.randrange(64), rng.randrange(64), rng.randrange(32)) for _ in range(100)]
    bits = [0]*4096
    for x, z, k in occupied:
        bits[64*z+x] |= 1 << k

    def vertical(column, k):
        below = (column << (31-k)) & 0xffffffff
        above = column >> k
        return min(CAP, 32-below.bit_length(), (above & -above).bit_length()-1 if above else CAP)

    def line(row, x):
        d = codes[row[x]]
        for i in range(1, CAP):
            if d <= codes[i]:
                break
            d = min(d, max(codes[i], codes[min(row[(x-i)&63], row[(x+i)&63])]))
        return round(f(d*255))

    def wrap(d):
        return abs((d+32) % 64 - 32)

    for k in range(32):
        y_pass = bytearray(vertical(b, k) for b in bits)
        x_pass = []
        for z in range(64):
            row = y_pass[z*64:z*64+64]
            x_pass.append(bytearray(line(row, x) for x in range(64)))
        for x, z in [(0, 0), (0, 63), (63, 0), (63, 63)] + [(rng.randrange(64), rng.randrange(64)) for _ in range(96)]:
            got = line([row[x] for row in x_pass], z)
            ref = min(CAP, min(max(wrap(u-x), wrap(v-z), abs(w-k)) for u, v, w in occupied))
            assert got == ref, (x, z, k, got, ref)


def distant_columns():
    # Optical integration must never wrap a tap to a different world
    # column. The last origin can be four material cells from the eye.
    pitch = 2 * PITCH[-1]
    assert 109000. + 4*PITCH[-1] + .5*pitch < 256*pitch
    for eye in (-29999983.75, -12261., -896., -1., 0., 896., 24561877.25):
        centre, residual = snap(eye, PITCH[-1])
        assert centre % 8 == 0
        for j in range(512):
            cell = (centre >> 1) + j - 256
            block = (2*cell + 1)*PITCH[-1]
            uv = ((centre >> 1) & 511) + f(f(f(block-eye)+residual)*f(1./pitch))
            assert (floor(uv) & 511) == (cell & 511)
            assert abs(uv - floor(uv) - .5) < .0001
    for move in (*range(-320, 321, 8), -100000, 100000):
        recorded = min(256, max(-256, move))
        for j in range(512):
            old = j + (move >> 1)
            entering = abs(recorded) == 256 or ((j + (recorded >> 1)) & 0xffffffff) >= 512
            assert entering or 0 <= old < 512
            if abs(move) < 256:
                assert entering == (not 0 <= old < 512)
    # Interleaving in absolute coordinates survives the four-cell
    # movement of the outer ring when its parent scrolls by eight.
    for j in range(-17, 16):
        for first in range(8):
            assert sum((j & 7) == ((i*5) & 7) for i in range(first, first+8)) == 1


def optical_tiles():
    # In split mode eight lanes share one column. A 2x4 tile of columns
    # must not alias a neighbour, and every vertical pair has one writer.
    seen = bytearray(128 * 128)
    for frame in range(8):
        part = (BATCH*frame) & 7
        for gx in range(16):
            for gy in range(16):
                for col in range(8):
                    x = (gx*2 + (col & 1))*4 + (part & 3)
                    z = (gy*4 + (col >> 1))*2 + (part >> 2)
                    seen[x + 128*z] += 1
    assert min(seen) == max(seen) == 1
    for col in range(8):
        pairs = [row + i*8 for row in range(8) for i in range(4)]
        assert sorted(pairs) == list(range(32))
        for k in pairs:
            j = 2*(31-k)+1
            # Both neighbouring optical samples and all their trilinear
            # taps in altitude fit into the same four-cell brick.
            assert {t//4 for t in (2*j-2, 2*j-1, 2*j, 2*j+1)} == {31-k}

    # Conservative support includes the camera's +/-4 texel residual
    # and the full +/-2 texel trilinear footprint. Check an independent
    # circle-versus-rectangle oracle in block units.
    for level, pitch in enumerate(PITCH):
        r_in = JOIN[level-1] if level else 0.
        r_out = END[level]
        covered = set()
        for x in range(0, 256, 2):
            for z in range(0, 256, 2):
                u, v = abs(x-127), abs(z-127)
                near = hypot(max(0., u-6), max(0., v-6))*pitch
                far = hypot(u+6, v+6)*pitch
                supported = (hypot(max(0., u-OPT_PAD), max(0., v-OPT_PAD)) <= r_out/pitch
                             and hypot(u+OPT_PAD, v+OPT_PAD) >= r_in/pitch)
                assert near > r_out or far < r_in or supported
                if supported:
                    covered.add((x, z))
        # During a scroll a reachable texel might be old but previously
        # outside optical support. It must be scheduled immediately too.
        for dx, dz in ((8, -8), (0, 16), (-24, -16), (24, 24)):
            previous = {(x-dx, z-dz) for x, z in covered}
            for x, z in covered - previous:
                u, v = abs(x+dx-127), abs(z+dz-127)
                new = not (0 <= x+dx < 256 and 0 <= z+dz < 256)
                assert new or hypot(max(0., u-OPT_PAD), max(0., v-OPT_PAD)) > r_out/pitch \
                    or hypot(u+OPT_PAD, v+OPT_PAD) < r_in/pitch


def clipmap():
    """A dirty workgroup must enter barriers together. Each optical column has one writer."""
    for pitch in PITCH:
        for world in (-30_000_000, -256.5, -.5, 0, 30_000_000):
            for t in (0, 1440, 65536.25):
                for wind in WIND:
                    x = world - t*wind
                    center, residual = snap(x, pitch)
                    assert center % 8 == 0 and abs(residual) <= 4*pitch
                    for j in (0, 1, 126, 254, 255):
                        world_cell = center + j - 128
                        p = world_cell*pitch + pitch//2 - x
                        grid = f(f(f(f(p)+residual)*f(1/pitch)) + (center & 255))
                        assert (floor(grid) & 255) == (world_cell & 255)
    for shift in range(-288, 289, 8):
        delta = min(256, max(-256, shift))
        for start in range(0, 256, 8):
            entered = [((i+delta) & 0xffffffff) >= 256 for i in range(start, start+8)]
            assert len(set(entered)) == 1 and entered[0] == (not 0 <= start+shift < 256)

    # The eight writers in cloud_develop publish 2x2x2 four-cell bricks.
    for start in (-264, -8, 0, 120, 248, 256):
        for lane in range(64):
            x, z = (start+(lane & 7)) & 255, ((lane >> 3)-start) & 255
            for y in range(8):
                writer = ((x >> 2) & 1) + 2*((z >> 2) & 1) + 4*(y >> 2)
                wx, wz = (start+writer) & 255, (-start) & 255
                tile = ((wx >> 3)*2+(writer & 1), (wz >> 3)*2+((writer >> 1) & 1), writer >> 2)
                assert tile == (x//4, z//4, y//4)

    phase = bytearray(128*128)
    cache = [None]*len(phase)
    cx, cz = -520, -256
    for frame, (dx, dz) in enumerate(((0, 0), (8, -8), (-16, 8), (-24, 0), (0, 24), (16, -16), (0, 0), (8, 8))):
        cx, cz = cx+dx, cz+dz
        relight = frame == 0
        sx, sz = (256, 256) if relight else (dx, dz)
        seen = bytearray(len(phase))
        for i in range(128*128):
            x, z = i & 127, i >> 7
            batch = (x >> 5) + 4*(z >> 6)
            part = (BATCH*frame + batch) & 7
            u, v = 2*((x & 31)*4 + (part & 3)), 2*((z & 63)*2 + (part >> 2))
            a, b = cx+u-128, cz+v-128
            key = ((a >> 1) & 127) + 128*((b >> 1) & 127)
            assert not seen[key]
            seen[key] = 1
            phase[key] += batch == 0
            new = ((u+sx) & 0xffffffff) >= 256 or ((v+sz) & 0xffffffff) >= 256
            assert new == (cache[key] != (a, b))
            if relight or new or batch == 0:
                cache[key] = a, b
            assert cache[key] == (a, b)
    assert min(phase) == max(phase) == 1

    # f0 is the final changing submission. Worst case: every optical ray
    # needs all four updated rings and each sky stripe needs all eight slices.
    for start in range(8):
        ready = 0
        columns = [0]*8
        sky = [False]*4
        for still in range(SETTLE):
            frame = start+still
            ready |= 1 << (frame & 3)
            columns[(BATCH*frame) & 7] = ready
            sky[frame & 3] = min(columns) == 15
            assert (ready == 15) == (still >= 3)
            assert (min(columns) == 15) == (still >= 10)
            assert all(sky) == (still >= 13)
        assert all(sky), (start, SETTLE)


def empty_interval(level, origin, eye, t, ray, k, distance):
    """Return (binary32 emptyStep, exact first possible trilinear support)."""
    pitch = PITCH[level]
    window = [snap(x, pitch) for x in origin]
    xy = [f(f(f(f(t*ray[i])+res)*f(1/pitch)) + (center & 255))
          for i, (center, res) in enumerate(window)]
    g = (*xy, k)
    bricks = [floor(a/4) for a in g]
    delta = [a*.25-b-.5 for a, b in zip(g, bricks)]
    half = f(distance-f(SHRINK))
    if max(map(abs, delta)) >= half:
        return 0, 0
    sign = [1 if v >= 0 else -1 for v in ray]
    face = [f(4*f(half-d*s)) for d, s in zip(delta, sign)]
    inv = [f(1/max(abs(v), 1e-6)) for v in ray]
    bound = f(k+face[2]*sign[2])
    vertical = f(abs(f(height_f(bound)-height_f(k)))*inv[2]) if 0 < bound < 128 else 1e8
    step = min(f(f(face[0]*pitch)*inv[0]), f(f(face[1]*pitch)*inv[1]), vertical)

    # Independent oracle. Fill every brick on the nearest possible shell.
    # A brick starts at 4b, first centre 4b+.5. Linear filtering reaches
    # one cell either side of each centre, hence open support (4b-.5,4b+4.5).
    # Unroll XZ around this sample. Altitude neither wraps nor crosses levels.
    bricks[2] = min(31, max(0, bricks[2]))
    limit = inf
    for i, b in enumerate(bricks):
        lo, hi = 4*(b-distance)+4.5, 4*(b+distance)-.5
        if i == 2:
            lo, hi = height(lo) if lo > 0 else -inf, height(hi) if hi < 128 else inf
            pos = eye + t*ray[2]
        else:
            center, res = window[i]
            pos = t*ray[i] + res + (center & 255)*pitch
            lo, hi = lo*pitch, hi*pitch
        if not lo < pos < hi:
            return step, 0
        if ray[i]:
            limit = min(limit, ((hi if ray[i] > 0 else lo)-pos)/ray[i])
    return step, limit


def rays(rng, count, join_pad):
    positive = blends = overshoots = 0
    minimum, worst = inf, 0
    for n in range(count):
        angle = rng.random()*tau if n % 5 else (n % 4)*tau/4
        dy = rng.choice((rng.uniform(-1, 1), rng.uniform(-1e-6, 1e-6), 0, -1, 1))
        flat = sqrt(1-dy*dy)
        d = tuple(map(f, (flat*cos(angle), flat*sin(angle), dy)))
        h = f(sqrt(f(f(d[0]*d[0]) + f(d[1]*d[1]))))
        at = f(rng.uniform(0, END[-1]))
        if n % 3 and h > .6:
            r = rng.choice(JOIN[:3]+END[:3])
            at = f(max(0, r+rng.uniform(-850, 850))/h)
        radius = f(at*h)
        level = next((i for i, r in enumerate(END) if radius < r), 3)
        target = rng.choice((rng.uniform(0, 128), 4*rng.randrange(33), rng.uniform(127.5, 128), rng.random()))
        eye = f(height(target)-at*d[2])
        k = cell(f(eye+f(at*d[2])))
        origin = (rng.uniform(-3e7, 3e7), rng.uniform(-3e7, 3e7))
        distances = (rng.randint(1, CAP), rng.randint(0, CAP))
        step, limit = empty_interval(level, origin, eye, at, d, k, distances[0])
        if step <= 0:
            continue
        positive += 1
        assert f(at+step)-at <= limit, (n, level, at, d, k, distances, step, limit)
        minimum = min(minimum, limit - (f(at+step)-at))
        if level < 3:
            inv = f(1/max(1e-6, h))
            join = f(JOIN[level]-f(join_pad))
            if radius >= join:
                blends += 1
                other, exact = empty_interval(level+1, origin, eye, at, d, k, distances[1])
                step = min(step, other)
                limit = min(limit, exact)
            else:
                step = min(step, f(f(join-radius)*inv))
                # Treat the not-yet-active level as fully occupied.
                extra = f(at+step)*hypot(d[0], d[1])-JOIN[level]
                if extra > 0:
                    overshoots += 1
                    worst = max(worst, extra)
            step = min(step, f(f(END[level]-radius)*inv))
        assert f(at+step)-at <= limit, (n, level, at, d, k, step, limit)
    print(f"{positive}/{count} positive intervals, {blends} overlapping, "
          f"minimum single-level margin {minimum:.6f} m")
    print(f"Join pad {join_pad:g} m: {overshoots} real-radius overruns, worst {worst:.9f} m")
    return overshoots


def slab(eye, dy):
    if not dy:
        return (0, END[-1]) if BASE <= eye <= BASE+EXTENT else None
    a, b = sorted((f((BASE-eye)/dy), f((BASE+EXTENT-eye)/dy)))
    a, b = max(0., a), min(END[-1], b)
    return (a, b) if a < b else None


def advance(width, slope, phase, clear, far=None):
    if clear <= 2*width or slope < f(.00128):
        return 1, width
    b = slope
    bound = phase if far is None else max(phase, far)
    ratio = f(b/f(1+f(b*bound)))
    cubic = f(.5 - f(b*f(f(1/3) - f(.25*b))))
    growth = f(f(f(1.44269504089)*b) * f(1 - f(b*cubic)))
    safe = f(f(clear-f(STEP_PAD))-f(f(bound-phase)*width))
    ratio_term = f(f(safe*ratio)/width)
    n = ceil(f(f(log2(f(1+ratio_term)))*f(1/growth)))
    skip = f(f(f(2**f(n*growth))-1)*f(width/b))
    return n, max(width, skip)


def sequencing(rng):
    # Clamping the reciprocal for the outer slab used to manufacture an
    # intersection below the base and cut a 24 km horizontal ray to 244 m.
    assert slab(3167.999755859375, 0) == (0, 24000)
    assert slab(95.99999237060547, 0) is None
    assert slab(3167.99609375, 1e-7) == (0, 24000)
    assert slab(95.9921875, 1e-8) is None
    for foot, slope in ((1.75, .00128), (1.75, .00435), (3.85, .0095), (4.6, .0108), (4., .017)):
        b = f(slope)
        for _ in range(512):
            ds = f(foot+b*rng.uniform(0, 22000))
            phase = f(rng.uniform(.07, .93))
            clear = f(rng.uniform(2.1*ds, 7000))
            if rng.randrange(2):
                # Stress a certificate ending within 1 cm of an ordinary sample.
                n = floor(log1p(clear*b/(ds*(1+b*phase)))/log1p(b))
                clear = f(ds*(1+b*phase)*expm1(n*log1p(b))/b - rng.uniform(0, .01))
            n, shift = advance(ds, b, phase, clear)
            # The previous sample is the last one this leap discards.
            prev = ds*(1+b*phase)*expm1((n-1)*log1p(b))/b
            exact = ds*expm1(n*log1p(b))/b
            assert 1 <= n and prev < clear and ds <= shift and abs(shift-exact) < .02, (ds, b, n, prev, clear)

    # Verify the final sample omitted by a jump as the temporal
    # offset gives way to the static spatial sequence. A change to a
    # later sample within the same interval is the dangerous case.
    def offset(t, animated, spatial):
        u = min(1., max(0., (t-200.)/50.))
        return animated+(spatial-animated)*u*u*(3.-2.*u)

    for foot, b in ((1.75, .00435), (3.85, .0095), (4.60, .0108)):
        for _ in range(4000):
            t = rng.uniform(0, 250.)
            width = f(foot+b*t)
            animated, spatial = rng.uniform(.07, .93), rng.uniform(.07, .93)
            phase = offset(t, animated, spatial)
            clear = f(rng.uniform(2.01*width, 2000.))
            n, _ = advance(width, f(b), f(phase), clear, f(spatial))
            prev = width*expm1((n-1)*log1p(b))/b
            last = prev+(width+b*prev)*offset(t+prev, animated, spatial)-width*phase
            assert last < clear, (t, n, last, clear)
    print("12,000 jumps across the dynamic/static phase transition OK")

    # One isolated voxel, eye high above level 0. Resetting the jitter
    # at the clearance boundary misses the entire visible tent function.
    def column(mode, eye=5000., phase=.90, slope=.0061, foot=1.25):
        phase, slope = f(phase), f(slope)
        t, end = slab(eye, -1)
        peak = 0
        while t < end:
            width = max(1., f(.08*f(sqrt(t))), f(foot+f(t*slope)))
            ds = min(width, end-t)
            at = f(t+f(ds*phase))
            k = cell(f(eye-at))
            dist = min(CAP, abs(min(31, int(k*.25))-1))
            clear, _ = empty_interval(0, (7, 7), eye, at, (0, 0, -1), k, dist)
            peak = max(peak, 1-abs(k-7.5))
            if mode == "reset":
                t = f(max(t+ds, at+clear))
            elif mode == "aligned" and clear > 2*width:
                t = f(t+advance(width, slope, phase, clear)[1])
            else:
                t = f(t+ds)
        return peak
    ref, old, new = (column(key) for key in ("ordinary", "reset", "aligned"))
    print(f"Single-voxel reference {ref:.5f}, reset {old:.5f}, aligned {new:.5f}")
    assert old == 0 and ref > .5 and abs(ref-new) < .01

    # All 64 strata of the allowed jitter range, including very distant
    # downward views where the smaller slope disables geometric jumps.
    cases = 0
    for eye in (3300., 5000., 8000., 23000.):
        fall = min(END[-1], eye-BASE)
        for foot, scale in ((1.75, .00435), (3.85, .0095), (4.60, .0108)):
            b = f(min(scale, (VERTICAL_LIMIT-foot)/fall))
            for j in range(64):
                phase = .07+.86*(j+.5)/64
                assert column("aligned", eye, phase, b, foot) > 0, (eye, scale, j)
                cases += 1
    print(f"Downward voxel support hit in all {cases} altitude, quality and phase cases")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path.cwd())
    parser.add_argument("--seed", type=int, default=2023)
    parser.add_argument("--rays", type=int, default=20000)
    parser.add_argument("--join-pad", type=float, help="override shader join guard for sensitivity tests")
    args = parser.parse_args()
    if not __debug__:
        raise SystemExit("Run without -O so the property checks are active.")
    constants(args.root)
    assert args.rays > 0
    if args.join_pad is None:
        args.join_pad = JOIN_PAD
    compressed_distance(Random(args.seed))
    clipmap()
    optical_tiles()
    distant_columns()
    sequencing(Random(args.seed))
    print("R8 transform, toroidal shifts, workgroups and optical updates OK")
    over = rays(Random(args.seed), args.rays, args.join_pad)
    if over:
        raise SystemExit("Clear interval crossed an unchecked cascade join")
