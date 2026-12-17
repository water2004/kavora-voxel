"""Tabulate the inverse CDF of the packed liquid cloud phase function."""
from pathlib import Path

import numpy as np


def write_inverse(folder, ice=False):
    asset = Path(__file__).resolve().parents[2] / "packs/kavora-voxel/sky/clouds/revelation_phase.bin"
    row = np.fromfile(asset, dtype="<f2", count=512, offset=2*512*2 if ice else 0).astype(np.float64)
    theta = np.linspace(np.pi, 0., 65537)
    mu = np.cos(theta)
    a = 2.*theta/np.pi - 1.
    u = .5+.5*a/(1.98-.98*np.abs(a))
    pdf = np.exp2(np.interp(511.*u/(.84+.16*u), np.arange(512), row))
    mass = np.pi*np.diff(mu)*(pdf[:-1]+pdf[1:])
    cdf = np.r_[0., np.cumsum(mass)]
    inverse = np.interp(np.linspace(0., 1., 8193), cdf/cdf[-1], mu)
    print("ice" if ice else "liquid", "phase normalization", cdf[-1], "g", np.trapezoid(inverse, dx=1./8192))
    folder.mkdir(parents=True, exist_ok=True)
    inverse.astype("<f4").tofile(folder / "inverse.f32")
