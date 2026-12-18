"""Cross-module contracts with android-app.

* contracts/analysis_geometry.json is written from the Kotlin constants by android-app GeometryContractTest; every
  value the app and this spike must share has to equal the Params / module defaults here.
* contracts/geometry_vectors.json is written by synth/geometry_vectors.py (VIXION_REGENERATE_CONTRACTS=1 rewrites it
  from this test); android-app GeometryVectorsTest recomputes the same outputs in Kotlin.
"""
from __future__ import annotations

import json
import os
from pathlib import Path

import numpy as np
import pytest

from synth import geometry_vectors
from vixion_spike import depth
from vixion_spike.config import DEFAULT_ROI, Params
from vixion_spike.depth import depth_input_size, normalize_depth, sample_depth, spearman_rho
from vixion_spike.flow import (HomographyStats, homography_sane, homography_stats, intrinsics, project,
                               symmetric_transfer)
from vixion_spike.gyro import rotation_between
from vixion_spike.scoring import Fusion, fused_score, verdict

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts"
VECTORS = CONTRACTS / "geometry_vectors.json"


def test_shared_constants_match_the_android_app():
    contract = json.loads((CONTRACTS / "analysis_geometry.json").read_text(encoding="utf-8"))
    defaults = Params()
    for name, value in contract["params"].items():
        assert getattr(defaults, name) == pytest.approx(value), name
    assert DEFAULT_ROI == pytest.approx(tuple(contract["roi"]))
    assert depth.PATCH == contract["depth_patch_px"] and depth.MIN_RANGE_FRAC == contract["depth_min_range_frac"]
    w, h = defaults.analysis_width, defaults.analysis_height
    assert list(depth_input_size(w, h, defaults.depth_short_side)) == contract["depth_input_size_for_analysis_frame"]
    assert contract["policies"] == {"resample": "INTER_AREA", "gyro_outside_sampled_range": "hold_nearest_rate",
                                    "degenerate_spearman": "abstain", "degenerate_homography": "abstain",
                                    "sweep_horizontal_motion": "median_gyro_compensated"}


@pytest.fixture(scope="module")
def vectors():
    if os.environ.get("VIXION_REGENERATE_CONTRACTS") == "1":
        geometry_vectors.main(["--out", str(VECTORS)])
    return json.loads(VECTORS.read_text(encoding="utf-8"))


def test_stored_outputs_follow_from_stored_inputs(vectors):
    """The Python functions applied to the stored inputs give the stored outputs (Kotlin checks the same)."""
    w, h = vectors["frame_px"]
    hfov = geometry_vectors.analysis_hfov_deg(Params())
    K = intrinsics(w, h, hfov)
    np.testing.assert_allclose(K.ravel(), vectors["K"], rtol=1e-12)
    gyro = vectors["gyro_camera_frame"]
    t0, t1 = (t / 1e9 for t in vectors["window_ns"])
    R = rotation_between(np.array(gyro["timestamps_ns"]) / 1e9, np.array(gyro["omega"]), t0, t1)
    np.testing.assert_allclose(R.ravel(), vectors["R_0N"], atol=1e-12)

    p0, pN, in_roi = np.array(vectors["p0"]), np.array(vectors["pN"]), np.array(vectors["in_roi"])
    h_rot = K @ R @ np.linalg.inv(K)
    derot = project(h_rot, p0)
    np.testing.assert_allclose(derot, vectors["derotated"], atol=1e-9)
    trans = np.linalg.norm(pN - derot, axis=1)[in_roi]
    assert float(np.median(trans)) == pytest.approx(vectors["trans_px"], rel=1e-9)
    H = np.array(vectors["h_roi"]).reshape(3, 3)
    assert symmetric_transfer(H, derot[in_roi], pN[in_roi]) == pytest.approx(vectors["r_roi"], rel=1e-9)

    w_, h_ = vectors["frame_px"]
    roi = tuple(float(v) for v in vectors["roi_px"])
    stats = homography_stats(H, derot[in_roi], pN[in_roi], Params().ransac_thresh_px, roi, w_, h_, h_rot)
    _assert_stats(stats, vectors["h_roi_stats"])
    assert homography_sane(vectors["r_roi"], stats, w_, h_, Params()) is vectors["h_roi_sane"] is True

    deg = vectors["degenerate_homography"]
    Hd = np.array(deg["h"]).reshape(3, 3)
    r_deg = symmetric_transfer(Hd, derot[in_roi], pN[in_roi])
    assert r_deg == pytest.approx(deg["r_roi"], rel=1e-9)
    deg_stats = homography_stats(Hd, derot[in_roi], pN[in_roi], Params().ransac_thresh_px, roi, w_, h_, h_rot)
    _assert_stats(deg_stats, deg["stats"])
    assert homography_sane(r_deg, deg_stats, w_, h_, Params()) is deg["sane"] is False

    d = vectors["depth"]
    normalized = normalize_depth(np.array(d["raw"], np.float32).reshape(d["raw_size"][1], d["raw_size"][0]))
    np.testing.assert_allclose(normalized.ravel(), d["normalized"], atol=1e-6)
    sampled = sample_depth(normalized, p0[in_roi], (w, h))
    np.testing.assert_allclose(sampled, d["sampled"], atol=1e-6)
    assert spearman_rho(sampled, trans) == pytest.approx(d["rho"], abs=1e-9)
    assert spearman_rho(np.array(vectors["degenerate_spearman"]["ai"]), np.array(vectors["degenerate_spearman"]["phys"])) is None

    f = vectors["fusion"]
    fusion = Fusion(f["w1"], f["r_sat"], f["tau_low"], f["tau_high"])
    assert fused_score(d["rho"], vectors["r_roi"], fusion.w1, fusion.r_sat) == pytest.approx(f["score"], rel=1e-12)
    row = {"gate_pass": True, "r_h_roi": vectors["r_roi"], "rho_s": d["rho"], "depth_variance": d["variance"]}
    assert verdict(row, fusion, True, Params().eps_flat) == f["verdict"]
    phone = vectors["phone_residual_regression"]
    assert not homography_sane(phone["r_roi"], stats, w_, h_, Params())
    assert verdict(row | {"r_h_roi": phone["r_roi"]}, fusion, True, Params().eps_flat) == phone["verdict"]


def _assert_stats(actual: HomographyStats, expected: dict) -> None:
    assert (actual.inliers, actual.points) == (expected["inliers"], expected["points"])
    for name in ("area_scale", "min_corner_w", "corner_outside_px", "max_local_distortion"):
        assert getattr(actual, name) == pytest.approx(expected[name], rel=1e-9, abs=1e-9), name


def test_live_pipeline_still_reproduces_the_vectors(vectors):
    """Re-tracking the synthetic sweep gives the stored tracks (fails after an intended change: regenerate)."""
    live = geometry_vectors.build()
    assert len(live["p0"]) == len(vectors["p0"])
    np.testing.assert_allclose(live["pN"], vectors["pN"], atol=1e-3)
    assert live["r_roi"] == pytest.approx(vectors["r_roi"], rel=1e-4)
    assert live["fusion"]["verdict"] == vectors["fusion"]["verdict"]
