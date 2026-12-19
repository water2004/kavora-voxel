"""Deterministic CPU checks for the moist-flow steps, independent of game resources."""

import argparse
from pathlib import Path

import numpy as np
from scipy import fft, ndimage as nd

from convection import open_solver


def kernels(flow):
    n = 31
    shape = (n, n, n)
    div = np.empty(shape, np.float32)
    curl = np.zeros((*shape, 4), np.float32)
    state = np.zeros((*shape, 8), np.float32)
    tmp = np.empty_like(state)

    # Stable layer at 24. Parameters in solver units, not real meteorological units.
    def force():
        flow.force(
            n, state, div, curl, 24.0, 0.28, 0.46, 1.04, 0.3, 0.82, 0.3, 0.15, 1.49, 0.88, 1, 11.0
        )

    def advance(pressure):
        flow.advect(n, state, pressure, tmp, 0.46, 24.0, 0.3, 0.15, 0.82, 1.49, 0.88, 1, 11.0)

    def check_domain():
        assert np.isfinite(state).all()
        assert (state[..., 5] >= 0).all()
        assert (state[..., 5] <= state[..., 3]).all()

    force()
    assert not div.any()
    assert not state.any()
    advance(np.zeros_like(div))
    assert not state.any()
    rising = state[7, 12, 12]
    rising[3] = 1.25
    dry = state[8, 13, 14]
    dry[3] = 0.22
    dry[4] = 0.1
    dry[5] = 0.18
    force()
    assert rising[5] > 0 and rising[4] > 0 and rising[1] > 0
    assert dry[5] < 0.18 and dry[4] < 0.1
    check_domain()
    print("Dry field, condensation and evaporative cooling OK")

    rng = np.random.default_rng(328)
    state[..., 0:3] = rng.normal(0, 0.35, (*shape, 3))
    state[..., 3] = rng.random(shape)
    state[..., 4] = rng.normal(0.12, 0.11, shape)
    state[..., 5] = 0.43 * state[..., 3]
    force()
    assert abs(div.sum(dtype=np.float64)) < 1.0e-3
    k = 2 * (np.cos(np.arange(n, dtype=np.float32) * np.pi / n) - 1)
    den = k[:, None, None] + k[None, :, None] + k[None, None, :]
    den[0, 0, 0] = 1
    spec = fft.dctn(div, workers=1)
    spec /= den
    spec[0, 0, 0] = 0
    p = fft.idctn(spec, workers=1)
    residual = nd.laplace(p, mode="reflect") - div
    rms = np.sqrt(np.mean(residual**2))
    assert rms < 1.0e-5
    assert np.max(np.abs(residual)) < 1.0e-4
    print(f"Neumann projection RMS {rms:.3g}")
    maximum = state[..., 3].max()
    advance(p)
    check_domain()
    assert state[..., 3].max() <= maximum
    print("Limited transport and total-water bound OK")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("library", type=Path)
    args = parser.parse_args()
    kernels(open_solver(args.library))


if __name__ == "__main__":
    main()
