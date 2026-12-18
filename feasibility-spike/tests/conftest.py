from __future__ import annotations

from pathlib import Path

import pytest

from synth.scenes import SceneKind, make_scene, write_clip
from vixion_spike.config import Params
from vixion_spike.flow import analyze_geometry
from vixion_spike.gyro import load_gyro, rotation_between
from vixion_spike.video import read_clip

ROI = (0.25, 0.25, 0.5, 0.5)


@pytest.fixture(scope="session")
def make_clip(tmp_path_factory):
    """Render (and cache) a SYNTHETIC clip; returns (video, gyro, layers)."""
    cache: dict = {}

    def build(kind: SceneKind, seed: int = 0, sweep_m: float = 0.10, yaw_total: float = 0.0):
        key = (kind, seed, sweep_m, yaw_total)
        if key not in cache:
            d = tmp_path_factory.mktemp("synthetic")
            layers = make_scene(kind, seed)
            write_clip(layers, d / "c.mp4", d / "c.csv", sweep_m, yaw_total)
            cache[key] = (d / "c.mp4", d / "c.csv", layers)
        return cache[key]

    return build


@pytest.fixture(scope="session")
def geometry(make_clip):
    def run(kind: SceneKind, use_gyro: bool = True, **kw):
        video, gyro, _ = make_clip(kind, **kw)
        clip = read_clip(video)
        R = None
        if use_gyro:
            R = rotation_between(*load_gyro(gyro), float(clip.times[0]), float(clip.times[-1]))
        return analyze_geometry(clip, ROI, Params(), R)

    return run
