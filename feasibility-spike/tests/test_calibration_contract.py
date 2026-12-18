"""contracts/calibration_v1.json is the single source of the calibrated fusion constants.

android-app FusionCalibrationTest asserts the Kotlin FusionConfig defaults against the same file.
"""
from __future__ import annotations

import json
from pathlib import Path

import pytest

from vixion_spike.calibration import calibrate, calibrate_rho_veto, min_relief_ratio
from vixion_spike.scoring import (CALIBRATION_V1_GEOMETRY_DEPTH, CALIBRATION_V1_GEOMETRY_DEPTH_VETO, CALIBRATION_V1_GEOMETRY_ONLY,
                                  DEFAULT_FUSION, DEFAULT_USE_DEPTH, Fusion, verdict, PASSED, RECAPTURE, INSUFFICIENT)

CONTRACT = json.loads((Path(__file__).resolve().parents[2] / "contracts" / "calibration_v1.json").read_text(encoding="utf-8"))


def _fusion(preset: dict) -> Fusion:
    return Fusion(preset["w1"], preset["r_sat"], preset["tau_low"], preset["tau_high"],
                  preset.get("min_relief_ratio", 0.0), preset.get("rho_veto"))


def test_python_defaults_equal_the_contract():
    presets = CONTRACT["presets"]
    assert CALIBRATION_V1_GEOMETRY_ONLY == _fusion(presets["geometry_only"])
    assert CALIBRATION_V1_GEOMETRY_DEPTH == _fusion(presets["geometry_depth"])
    assert CALIBRATION_V1_GEOMETRY_DEPTH_VETO == _fusion(presets["geometry_depth_veto"])
    assert DEFAULT_FUSION == CALIBRATION_V1_GEOMETRY_ONLY and CONTRACT["default_preset"] == "geometry_only"
    assert DEFAULT_USE_DEPTH is presets["geometry_only"]["use_depth"] is False
    assert presets["geometry_depth"]["use_depth"] is True


def test_provenance_is_recorded_and_preliminary():
    assert CONTRACT["status"].startswith("PRELIMINARY")
    assert CONTRACT["calibration_clip_count"] == 8 and CONTRACT["test_clip_count"] == 8
    assert CONTRACT["screens"] == ["laptop_ips"]
    assert CONTRACT["presets"]["geometry_only"]["measured_test"]["far"] == "0/4"


def _row(label: str, r: float, trans: float = 80.0, rho: float | None = None, var: float | None = None) -> dict:
    return {"label": label, "gate_pass": True, "r_h_roi": r, "trans_px": trans, "rho_s": rho, "depth_variance": var,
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


def test_low_relief_gate_only_downgrades_a_suspicion_on_a_short_sweep():
    f = DEFAULT_FUSION
    needed = f.tau_low * f.r_sat / f.min_relief_ratio  # px of translation a real item must have moved to rise above tau_low
    assert verdict(_row("replay", 0.5, trans=needed + 1.0), f, False, 0.01) == RECAPTURE
    assert verdict(_row("replay", 0.5, trans=needed - 1.0), f, False, 0.01) == INSUFFICIENT
    assert verdict(_row("replay", 0.5, trans=None), f, False, 0.01) == INSUFFICIENT  # no measured translation: cannot rule a real item out
    # it never touches a pass: a short sweep with a large residual still passes
    assert verdict(_row("real", 8.0, trans=needed - 1.0), f, False, 0.01) == PASSED


def test_depth_veto_can_only_downgrade_a_geometry_pass():
    f = CALIBRATION_V1_GEOMETRY_DEPTH_VETO
    informative = {"var": 0.05}
    assert verdict(_row("real", 8.0, rho=0.8, **informative), f, False, 0.01) == PASSED
    assert verdict(_row("replay", 8.0, rho=f.rho_veto - 0.01, **informative), f, False, 0.01) == INSUFFICIENT
    assert verdict(_row("replay", 8.0, rho=f.rho_veto, **informative), f, False, 0.01) == PASSED
    # a flat or undefined depth map is not evidence: it never vetoes
    assert verdict(_row("replay", 8.0, rho=-0.9, var=0.001), f, False, 0.01) == PASSED
    assert verdict(_row("replay", 8.0, rho=None, var=0.05), f, False, 0.01) == PASSED
    # depth never creates a pass nor removes a suspicion
    assert verdict(_row("real", 0.5, rho=0.99, **informative), f, False, 0.01) == RECAPTURE
    assert verdict(_row("real", 2.2, rho=0.99, **informative), f, False, 0.01) == INSUFFICIENT


def test_calibration_derives_the_relief_ratio_and_veto_from_calibration_rows_only():
    cal = [_row("real", 3.0, trans=60.0, rho=0.7, var=0.05), _row("real", 12.0, trans=120.0, rho=0.8, var=0.05),
           _row("replay", 0.8, rho=0.1, var=0.05), _row("replay", 1.0, rho=-0.3, var=0.05)]
    assert min_relief_ratio(cal, False, 0.01) == pytest.approx(0.05)
    assert min_relief_ratio(cal, True, 0.01) == 0.0
    assert calibrate_rho_veto(cal, 0.01) == pytest.approx(0.1 + (0.7 - 0.1) / 3)
    overlapping = cal + [_row("replay", 1.0, rho=0.75, var=0.05)]
    with pytest.raises(ValueError):
        calibrate_rho_veto(overlapping, 0.01)
