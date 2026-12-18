"""Fusion rule and 3-state verdict (spec 4.4). Pure functions shared by evaluator and the Android port."""
from __future__ import annotations

from dataclasses import dataclass, replace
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
    """S = w1*clip(rho_s,0,1) + (1-w1)*clip(r_H/r_sat,0,1); PASSED if S>=tau_high, RECAPTURE if S<=tau_low.

    ``min_relief_ratio`` (px of ROI residual per px of lateral translation, geometry-only score) is the smallest ratio a
    real calibration clip showed. A suspicion (RECAPTURE) needs ``trans_px * min_relief_ratio >= tau_low * r_sat``: a
    shorter sweep could not have shown a low-relief real item above the suspect band, so it abstains. 0 disables it.
    ``rho_veto`` (depth veto, with w1 = 0) downgrades a geometry PASS to INSUFFICIENT when the depth rank correlation
    is defined, the depth map is not flat and rho is below it. Depth can never create a pass. None disables it.
    """
    w1: float
    r_sat: float
    tau_low: float
    tau_high: float
    min_relief_ratio: float = 0.0
    rho_veto: float | None = None


# Calibration v1 operating points. PRELIMINARY - 8 calibration clips, one replay screen, one phone, no sanity clips
# yet. Source of truth: contracts/calibration_v1.json (tests/test_calibration_contract.py asserts equality; the
# android-app FusionConfig defaults are asserted against the same file). Every other threshold is retained/uncalibrated.
CALIBRATION_V1_GEOMETRY_ONLY = Fusion(w1=0.0, r_sat=4.0, tau_low=0.48447666974732795, tau_high=0.627387774158304,
                                      min_relief_ratio=0.048117921749654284)
CALIBRATION_V1_GEOMETRY_DEPTH = Fusion(w1=0.8, r_sat=8.0, tau_low=0.2810947161329349, tau_high=0.4936003353901077)
CALIBRATION_V1_GEOMETRY_DEPTH_VETO = replace(CALIBRATION_V1_GEOMETRY_ONLY, rho_veto=0.24043360381939097)
DEFAULT_FUSION = CALIBRATION_V1_GEOMETRY_ONLY  # depth correlation is not part of the default pass score (w1 = 0)
DEFAULT_USE_DEPTH = False


def fused_score(rho_s: float | None, r_roi: float, w1: float, r_sat: float) -> float:
    r_norm = float(np.clip(r_roi / r_sat, 0.0, 1.0))
    if w1 == 0.0:
        return r_norm
    return w1 * float(np.clip(rho_s, 0.0, 1.0)) + (1.0 - w1) * r_norm


def background_leakage(row: Mapping[str, Any]) -> bool:
    """Planar ROI inside a sane, non-planar border (spec 4.2), as Android FusionEngine.leakage. Geometry only."""
    border = row.get("r_h_border")
    roi = row.get("r_h_roi")
    return (row.get("border_homography_sane") is True and border is not None and roi is not None
            and border >= _ANALYSIS.leakage_border_min_px and roi <= _ANALYSIS.leakage_roi_max_px)


def quality_fails(row: Mapping[str, Any]) -> bool:
    """The geometry quality gates, which always abstain, whatever the configuration."""
    return not row["gate_pass"] or not residual_sane(
        row.get("r_h_roi"), _ANALYSIS.analysis_width, _ANALYSIS.analysis_height, _ANALYSIS,
    )


def _depth_informative(row: Mapping[str, Any], eps_flat: float) -> bool:
    return row["depth_variance"] is not None and row["depth_variance"] >= eps_flat and row["rho_s"] is not None


def abstains(row: Mapping[str, Any], use_depth: bool, eps_flat: float) -> bool:
    """Quality gates (always); flat-scene and degenerate-correlation gates (fused depth configuration only), in the
    order android-app FusionEngine.decide applies them. A sane-border leakage is decided before the depth gates."""
    if quality_fails(row):
        return True
    return use_depth and not background_leakage(row) and not _depth_informative(row, eps_flat)


def relief_insufficient(row: Mapping[str, Any], fusion: Fusion) -> bool:
    """True when the sweep was too short for a low residual to count as suspicion (needs a measured translation)."""
    if fusion.min_relief_ratio <= 0:
        return False
    trans = row.get("trans_px")
    return trans is None or trans * fusion.min_relief_ratio < fusion.tau_low * fusion.r_sat


def verdict(row: Mapping[str, Any], fusion: Fusion, use_depth: bool, eps_flat: float) -> str:
    """``use_depth`` is the fused depth configuration (w1 > 0). A geometry-only fusion with ``rho_veto`` set is the
    depth-veto configuration: it needs rows extracted with depth, but depth only ever downgrades a pass."""
    if quality_fails(row):
        return INSUFFICIENT
    if background_leakage(row):
        return RECAPTURE
    if abstains(row, use_depth, eps_flat):
        return INSUFFICIENT
    s = fused_score(row.get("rho_s"), row["r_h_roi"], fusion.w1 if use_depth else 0.0, fusion.r_sat)
    if s >= fusion.tau_high:
        vetoed = (not use_depth and fusion.rho_veto is not None and _depth_informative(row, eps_flat)
                  and row["rho_s"] < fusion.rho_veto)
        return INSUFFICIENT if vetoed else PASSED
    if s <= fusion.tau_low:
        return INSUFFICIENT if not use_depth and relief_insufficient(row, fusion) else RECAPTURE
    return INSUFFICIENT
