"""Screen-artifact features on SYNTHETIC patterns only (no real recordings): they check the maths, not the field value."""
from __future__ import annotations

import cv2
import numpy as np

from vixion_spike.artifact import (
    FEATURE_NAMES, artifact_flagged, calibrate_flag, chroma_hf_ratio, compute_features, flatness_cv, fuse_with_geometry,
    glare_frac, moire_peak_ratio, separable_rules,
)

ROI = (0.0, 0.0, 1.0, 1.0)
RNG = np.random.default_rng(0)


def _natural(n: int = 512) -> np.ndarray:
    """SYNTHETIC natural-ish texture: smoothed noise with a 1/f-like spectrum."""
    img = cv2.GaussianBlur(RNG.normal(128, 40, (n, n)).astype(np.float32), (0, 0), 3)
    return np.clip(img, 0, 255)


def _grid(n: int = 512, period: float = 3.0) -> np.ndarray:
    """SYNTHETIC pixel-grid / moire stand-in: natural texture plus a weak sinusoidal grid of the given period (px)."""
    y, x = np.mgrid[0:n, 0:n]
    grid = 12 * (np.sin(2 * np.pi * x / period) + np.sin(2 * np.pi * y / period))
    return np.clip(_natural(n) + grid, 0, 255)


def test_grid_scores_higher_than_natural_noise():
    assert moire_peak_ratio(_grid()) > 3 * moire_peak_ratio(_natural())


def test_pure_noise_ratio_is_modest_and_stable():
    noise = RNG.normal(128, 30, (512, 512)).astype(np.float32)
    assert moire_peak_ratio(noise) < 15


def test_grid_with_non_integer_period_still_detected():
    assert moire_peak_ratio(_grid(period=3.37)) > 2 * moire_peak_ratio(_natural())


def test_flat_patch_does_not_divide_by_zero():
    assert moire_peak_ratio(np.full((256, 256), 90, np.float32)) == 0.0


def test_glare_fraction():
    g = np.full((100, 100), 100, np.float32)
    g[:10, :] = 255
    assert glare_frac(g) == 0.1


def test_flatness_even_vs_gradient():
    even = np.full((128, 128), 120, np.float32)
    ramp = np.tile(np.linspace(10, 240, 128, dtype=np.float32), (128, 1))
    assert flatness_cv(even) < 1e-6 < flatness_cv(ramp)


def test_chroma_hf_detects_channel_decorrelated_pattern():
    base = _natural()
    gray = cv2.merge([base, base, base])
    fringed = gray.copy()
    fringed[..., 2] = np.roll(base, 1, axis=1)   # R shifted by a pixel against B: sub-pixel style fringe
    assert chroma_hf_ratio(fringed) > 5 * chroma_hf_ratio(gray) + 0.01


def test_compute_features_uses_roi_and_returns_all_names():
    img = cv2.merge([_grid()] * 3).astype(np.uint8)
    f = compute_features(img, (0.0, 0.0, 1.0, 1.0)).as_dict()
    assert set(f) == set(FEATURE_NAMES)
    assert compute_features(img, (0.25, 0.25, 0.5, 0.5)).moire_peak_ratio > 0


def test_calibrate_flag_midpoint_when_separable_and_extreme_real_otherwise():
    sep = calibrate_flag([1, 2, 3], [10, 12], "f")
    assert sep.separable_on_calibration and sep.direction == 1 and sep.threshold == 6.5
    low = calibrate_flag([10, 12], [1, 2], "f")
    assert low.direction == -1 and low.flags(1.0) and not low.flags(11.0)
    overlap = calibrate_flag([1, 5, 3], [2, 9], "f", direction=1)
    assert not overlap.separable_on_calibration and overlap.threshold == 5 and not overlap.flags(5) and overlap.flags(9)


def test_separable_rules_and_flag():
    cal = [{"label": "real", **dict.fromkeys(FEATURE_NAMES, 1.0)}, {"label": "real", **dict.fromkeys(FEATURE_NAMES, 2.0)},
           {"label": "replay", "moire_peak_ratio": 9.0, "glare_frac": 1.5, "flatness_cv": 1.5, "chroma_hf_ratio": 1.5}]
    rules = separable_rules(cal)
    assert {r.feature for r in rules} == {"moire_peak_ratio"}
    assert artifact_flagged({"moire_peak_ratio": 8.0}, rules) and not artifact_flagged({"moire_peak_ratio": 1.0}, rules)
    assert not artifact_flagged({}, rules)   # missing feature never flags


def test_fusion_can_remove_a_pass_but_never_create_one():
    assert fuse_with_geometry("CAPTURE_CHECKS_PASSED", True) == "RECAPTURE_SUSPECTED"
    assert fuse_with_geometry("INSUFFICIENT_EVIDENCE", True) == "RECAPTURE_SUSPECTED"
    assert fuse_with_geometry("CAPTURE_CHECKS_PASSED", False) == "CAPTURE_CHECKS_PASSED"
    assert fuse_with_geometry("RECAPTURE_SUSPECTED", False) == "RECAPTURE_SUSPECTED"
