"""Check a generated RGBA8 chain. Requires NumPy and SciPy, no inputs other than the bake."""

from __future__ import annotations
import argparse
import gzip
import hashlib
import json
from pathlib import Path

import numpy as np
from scipy import fft

CHANNELS = "RGBA"
SHIFTS = [1, 2, 4, 6, 8, 12, 16, 24, 32]
BANDS = [0, 2, 4, 8, 16, 32, 64, 112]
QUANTILES = [0.01, 0.05, 0.1, 0.2, 0.25, 0.3, 0.4, 0.5, 0.6, 0.7, 0.75, 0.8, 0.9, 0.95, 0.99]


def rounded(a):
    return np.round(np.asarray(a, dtype=float), 5).tolist()


def scalar_stats(x):
    """Input shape (height, z, x), in bytes. Power under the 3D periodic DFT."""
    n = x.shape[0]
    hist = np.bincount(x.ravel(), minlength=256)
    q = np.searchsorted(hist.cumsum(), np.asarray(QUANTILES) * x.size) / 255.0
    f = x.astype("f") / 255.0
    mean = f.mean(dtype=np.float64)
    f -= float(mean)
    std = f.std(dtype=np.float64)
    diff = [np.diff(f, axis=i) for i in range(3)]
    rms = np.sqrt([np.mean(a * a, dtype=np.float64) for a in diff])
    seam = [np.take(f, 0, i) - np.take(f, -1, i) for i in range(3)]
    ratio = np.sqrt([np.mean(a * a, dtype=np.float64) for a in seam]) / np.maximum(1.0e-8, rms)
    s = fft.rfftn(f, workers=1)
    power = s.real**2 + s.imag**2
    corr = fft.irfftn(power, workers=1)
    corr /= max(corr[0, 0, 0], 1.0e-8)
    rows = np.stack([corr[:, 0, 0], corr[0, :, 0], corr[0, 0, :]])
    c = rows.mean(0)[SHIFTS]
    # Detect hidden subperiods by checking all offsets farther than one
    # third of a cycle, including oblique shifts on the 3D torus.
    d2 = (np.fft.fftfreq(n) * n).astype("f") ** 2
    far = d2[:, None, None] + d2[None, :, None] + d2[None, None, :] > (n / 3) ** 2
    off_peak = float(np.max(corr[far]))
    power[..., 1:-1] *= 2.0
    k = (np.fft.fftfreq(n) * n).astype("f") ** 2
    r = np.sqrt(k[:, None, None] + k[None, :, None] + k[None, : n // 2 + 1])
    ring = np.rint(r).astype(np.int32)
    ps = np.bincount(ring.ravel(), power.ravel(), minlength=112)
    ps /= max(ps.sum(), 1.0e-9)
    energy = [ps[a:b].sum() for a, b in zip(BANDS[:-1], BANDS[1:])]
    return dict(
        mean=rounded(mean),
        std=rounded(std),
        q=rounded(q),
        off_peak=rounded(off_peak),
        seam=rounded(ratio),
        rms=rounded(rms),
        ac=rounded(c),
        bands=rounded(energy),
        k50=int(np.searchsorted(ps.cumsum(), 0.5)),
        k90=int(np.searchsorted(ps.cumsum(), 0.9)),
    )


def erosion_stats(field):
    """Sample a reproducible subset of points across the volume. Skip the near HF term."""
    x = np.random.default_rng(64331).choice(field.reshape(-1, 4), 262144, replace=False)
    r, g, b, a = (x.astype("f") / 255.0).T
    out = {}
    for p in (0.05, 0.1, 0.2, 0.3, 0.5, 0.7, 0.9):
        ew = r + p * (g - r)
        eb = 0.3 * (b + p**0.25 * (a - b))

        def row(e):
            value = np.clip((p - e) / np.maximum(1.0 - e, 1.0e-6), 0, 1)
            return rounded([e.mean(), value.mean(), value.std(), (value > 0).mean()])

        out[str(p)] = [row(ew), row(eb)]
    return out


def diagnostics(field):
    assert field.shape == (128, 128, 128, 4) and field.dtype == np.uint8
    out = dict(
        channels=CHANNELS,
        quantiles=QUANTILES,
        periods=SHIFTS,
        bands=BANDS,
        stats={key: scalar_stats(field[..., i]) for i, key in enumerate(CHANNELS)},
        corr=rounded(np.corrcoef(field.reshape(-1, 4).T)),
        erosion=erosion_stats(field),
    )
    return out


def report(out):
    for k, c in out["stats"].items():
        print(
            k,
            "mean/std",
            c["mean"],
            c["std"],
            "p10/50/90",
            np.array(c["q"])[[2, 7, 12]],
            "k50/90",
            c["k50"],
            c["k90"],
        )
        print("  spectrum", np.round(c["bands"], 4), "ac", np.round(c["ac"], 3))
        print(
            "  peak beyond 1/3 tile",
            c["off_peak"],
            "RMS diff",
            np.round(c["rms"], 5),
            "outer/inner",
            np.round(c["seam"], 3),
        )
    print("correlations", np.round(out["corr"], 4))
    for p, row in out["erosion"].items():
        print(
            p,
            "wispy/billowy [mean E, mean P after, std P after, occupied]",
            np.round(row, 4).ravel(),
        )


def validate(path):
    data = path.read_bytes()
    if path.suffix == ".gz":
        data = gzip.decompress(data)
    assert len(data) == 9586980, "unexpected size"
    levels = {}
    prev = None
    i = 0
    for n in (128, 64, 32, 16, 8, 4, 2, 1):
        field = np.frombuffer(data, np.uint8, 4 * n**3, offset=i).reshape(n, n, n, 4)
        i += field.nbytes
        if n == 128:
            out = diagnostics(field)
            report(out)
        else:
            assert prev is not None
            b = prev.reshape(n, 2, n, 2, n, 2, 4)
            box = ((b.sum(axis=(1, 3, 5), dtype=np.uint16) + 4) // 8).astype(np.uint8)
            assert np.array_equal(field, box), (
                f"at mip {n}, expected exact rounded byte box filter"
            )
        prev = field
        rows = field.reshape(-1, 4)
        means, stds = rows.mean(0) / 255.0, rows.std(0) / 255.0
        print("mip", n, "mean/std", np.round(means, 4), np.round(stds, 4))
        levels[n] = dict(mean=rounded(means), std=rounded(stds))
    out["mips"] = levels
    out["sha256"] = hashlib.sha256(data).hexdigest()
    print("sha256", out["sha256"])
    return out


def verify_transfers():
    """Check the generated threshold convention independently of a scene."""
    from billows import wispy_erosion, billowy_erosion

    x = np.linspace(0.0, 1.0, 4097)
    y = 0.25
    ew, eb = wispy_erosion(x), billowy_erosion(x, y)
    assert np.all(np.diff(ew) >= 0) and ew[0] < ew[-1]
    assert np.all(np.diff(eb) <= 0) and eb[0] > eb[-1]
    assert np.all((ew >= 0) & (ew <= 1))
    assert np.all((eb >= 0) & (eb <= 1))
    # Two descending fits, tested against the simplified implementation.
    first = 1.0 - np.clip((x + 0.6) / 1.481, 0.0, 1.0)
    second = 1.0 - np.clip((first - 0.3) / 0.4, 0.0, 1.0)
    np.testing.assert_allclose(ew, second**4, atol=1.0e-12)
    # Increasing a threshold must never add density.
    for p in (0.01, 0.1, 0.3, 0.5, 0.8, 0.99):
        q = np.clip((p - x) / np.maximum(1.0 - x, 1.0e-7), 0.0, 1.0)
        assert np.all(np.diff(q) <= 0)
    print("transfer checks passed")


def verify_default(out):
    """Broad regression bounds for the documented default seed only."""
    for name, m, sd, k, h in zip(
        CHANNELS,
        (0.126, 0.135, 0.389, 0.397),
        (0.182, 0.181, 0.210, 0.217),
        (2, 4, 4, 5),
        (7, 15, 12, 17),
    ):
        row = out["stats"][name]
        assert abs(row["mean"] - m) < 0.01 and abs(row["std"] - sd) < 0.01, name
        assert abs(row["k50"] - k) <= 1 and abs(row["k90"] - h) <= 2, name
        assert 0.5 < min(row["seam"]) and max(row["seam"]) < 1.5, name
        assert row["off_peak"] < 0.65, name
    for a, b, target in ((0, 1, 0.13), (2, 3, 0.04)):
        assert abs(out["corr"][a][b] - target) < 0.025
    wispy, billowy = out["erosion"]["0.1"]
    assert abs(wispy[3] - 0.64) < 0.04 and abs(billowy[3] - 0.38) < 0.04
    print("distribution checks passed")


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("path", type=Path)
    p.add_argument("--json", type=Path)
    p.add_argument(
        "--check-default",
        action="store_true",
        help="check the documented seed with the generator beside this file",
    )
    args = p.parse_args()
    out = validate(args.path)
    if args.check_default:
        verify_transfers()
        verify_default(out)
    if args.json:
        args.json.write_text(json.dumps(out, indent=2), encoding="utf8")
