"""contracts/calibration_v1.json is the single source of the calibrated fusion constants.

android-app FusionCalibrationTest asserts the Kotlin FusionConfig defaults against the same file.
"""
from __future__ import annotations

import json
from pathlib import Path

import pytest

from vixion_spike.calibration import calibrate
from vixion_spike.scoring import (CALIBRATION_V1_GEOMETRY_DEPTH, CALIBRATION_V1_GEOMETRY_ONLY, DEFAULT_FUSION,
                                  DEFAULT_USE_DEPTH, Fusion, verdict, PASSED, RECAPTURE, INSUFFICIENT)

CONTRACT = json.loads((Path(__file__).resolve().parents[2] / "contracts" / "calibration_v1.json").read_text(encoding="utf-8"))


def _fusion(preset: dict) -> Fusion:
    return Fusion(preset["w1"], preset["r_sat"], preset["tau_low"], preset["tau_high"])


def test_python_defaults_equal_the_contract():
    presets = CONTRACT["presets"]
    assert CALIBRATION_V1_GEOMETRY_ONLY == _fusion(presets["geometry_only"])
    assert CALIBRATION_V1_GEOMETRY_DEPTH == _fusion(presets["geometry_depth"])
    assert DEFAULT_FUSION == CALIBRATION_V1_GEOMETRY_ONLY and CONTRACT["default_preset"] == "geometry_only"
    assert DEFAULT_USE_DEPTH is presets["geometry_only"]["use_depth"] is False
    assert presets["geometry_depth"]["use_depth"] is True


def test_provenance_is_recorded_and_preliminary():
    assert CONTRACT["status"].startswith("PRELIMINARY")
    assert CONTRACT["calibration_clip_count"] == 8 and CONTRACT["test_clip_count"] == 8
    assert CONTRACT["screens"] == ["laptop_ips"]
    assert CONTRACT["presets"]["geometry_only"]["measured_test"]["far"] == "0/4"


def _row(label: str, r: float) -> dict:
    return {"label": label, "gate_pass": True, "r_h_roi": r, "rho_s": None, "depth_variance": None,
            "r_h_border": None, "border_homography_sane": False, "geometry_ms": 1.0, "depth_ms": None}


def test_geometry_only_default_verdicts_follow_the_band():
    f = DEFAULT_FUSION
    assert verdict(_row("real", 4.0), f, DEFAULT_USE_DEPTH, 0.01) == PASSED          # S = 1.0
    assert verdict(_row("replay", 0.5), f, DEFAULT_USE_DEPTH, 0.01) == RECAPTURE     # S = 0.125
    assert verdict(_row("real", 2.2), f, DEFAULT_USE_DEPTH, 0.01) == INSUFFICIENT    # S = 0.55 inside the band


def test_grid_search_tuner_still_produces_geometry_only_constants():
    rows = [_row("real", r) for r in (3.5, 4.0, 5.0, 6.0)] + [_row("replay", r) for r in (0.3, 0.5, 0.8, 1.0)]
    fusion = calibrate(rows, use_depth=False, eps_flat=0.01)
    assert fusion.w1 == 0.0
    assert fusion.tau_low <= fusion.tau_high
    assert all(verdict(r, fusion, False, 0.01) == PASSED for r in rows if r["label"] == "real")
    assert all(verdict(r, fusion, False, 0.01) != PASSED for r in rows if r["label"] == "replay")
