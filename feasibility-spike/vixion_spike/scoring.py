"""Fusion rule and 3-state verdict (spec 4.4). Pure functions shared by evaluator and the Android port."""
from __future__ import annotations

from dataclasses import dataclass
from typing import Any, Mapping

import numpy as np

from .config import Params
from .flow import residual_sane

_ANALYSIS = Params()

PASSED = "CAPTURE_CHECKS_PASSED"
RECAPTURE = "RECAPTURE_SUSPECTED"
INSUFFICIENT = "INSUFFICIENT_EVIDENCE"


@dataclass(frozen=True, slots=True)
class Fusion:
    """S = w1*clip(rho_s,0,1) + (1-w1)*clip(r_H/r_sat,0,1); PASSED if S>=tau_high, RECAPTURE if S<=tau_low."""
    w1: float
    r_sat: float
    tau_low: float
    tau_high: float


# Calibration v1 operating points. PRELIMINARY - 8 calibration clips, one replay screen, one phone, no sanity clips
# yet. Source of truth: contracts/calibration_v1.json (tests/test_calibration_contract.py asserts equality; the
# android-app FusionConfig defaults are asserted against the same file). Every other threshold is retained/uncalibrated.
CALIBRATION_V1_GEOMETRY_ONLY = Fusion(w1=0.0, r_sat=4.0, tau_low=0.48447666974732795, tau_high=0.627387774158304)
CALIBRATION_V1_GEOMETRY_DEPTH = Fusion(w1=0.8, r_sat=8.0, tau_low=0.2810947161329349, tau_high=0.4936003353901077)
DEFAULT_FUSION = CALIBRATION_V1_GEOMETRY_ONLY  # depth correlation is not part of the default pass score (w1 = 0)
DEFAULT_USE_DEPTH = False


def fused_score(rho_s: float | None, r_roi: float, w1: float, r_sat: float) -> float:
    r_norm = float(np.clip(r_roi / r_sat, 0.0, 1.0))
    if w1 == 0.0:
        return r_norm
    return w1 * float(np.clip(rho_s, 0.0, 1.0)) + (1.0 - w1) * r_norm


def background_leakage(row: Mapping[str, Any], use_depth: bool) -> bool:
    """Same planar ROI / non-planar border shortcut as Android. Rows need a measured, sane border fit."""
    border = row.get("r_h_border")
    roi = row.get("r_h_roi")
    return (use_depth and row.get("border_homography_sane") is True and border is not None and roi is not None
            and border >= _ANALYSIS.leakage_border_min_px and roi <= _ANALYSIS.leakage_roi_max_px)


def abstains(row: Mapping[str, Any], use_depth: bool, eps_flat: float) -> bool:
    """Quality gate (always); flat-scene and degenerate-correlation gates (depth configuration only), in the order
    android-app FusionEngine.decide applies them."""
    if not row["gate_pass"] or not residual_sane(
        row.get("r_h_roi"), _ANALYSIS.analysis_width, _ANALYSIS.analysis_height, _ANALYSIS,
    ):
        return True
    return use_depth and (row["depth_variance"] is None or row["depth_variance"] < eps_flat
                          or (row["rho_s"] is None and not background_leakage(row, use_depth)))


def verdict(row: Mapping[str, Any], fusion: Fusion, use_depth: bool, eps_flat: float) -> str:
    if abstains(row, use_depth, eps_flat):
        return INSUFFICIENT
    if background_leakage(row, use_depth):
        return RECAPTURE
    s = fused_score(row.get("rho_s"), row["r_h_roi"], fusion.w1 if use_depth else 0.0, fusion.r_sat)
    if s >= fusion.tau_high:
        return PASSED
    if s <= fusion.tau_low:
        return RECAPTURE
    return INSUFFICIENT
