"""Fusion, calibration discipline, depth gate and correlation. Uses SYNTHETIC rows/clips only."""
from __future__ import annotations

import numpy as np
import pytest

from synth.scenes import SIZE, oracle_inverse_depth
from vixion_spike.calibration import calibrate, evaluate
from vixion_spike.config import Params
from vixion_spike.depth import depth_input_size, depth_signals, normalize_depth, sample_depth, spearman_rho
from vixion_spike.pipeline import ClipSpec, process_clip
from vixion_spike.scoring import INSUFFICIENT, PASSED, RECAPTURE, Fusion, fused_score, verdict

EPS_FLAT = Params().eps_flat


def row(label, r_h, rho=0.5, var=0.2, gate=True):
    return {"label": label, "r_h_roi": r_h, "rho_s": rho, "depth_variance": var, "gate_pass": gate,
            "trans_px": 80.0, "geometry_ms": 100.0, "depth_ms": 400.0}


def test_fused_score_bounds_and_weights():
    assert fused_score(0.5, 4.0, 0.0, 8.0) == pytest.approx(0.5)   # geometry only ignores rho
    assert fused_score(1.5, 100.0, 0.4, 8.0) == pytest.approx(1.0)  # both clipped
    assert fused_score(-0.7, 0.0, 0.4, 8.0) == 0.0


def test_verdict_three_states_and_gates():
    f = Fusion(0.5, 8.0, 0.2, 0.6)
    assert verdict(row("real", 8.0, 1.0), f, True, EPS_FLAT) == PASSED
    assert verdict(row("replay", 0.0, 0.0), f, True, EPS_FLAT) == RECAPTURE
    assert verdict(row("real", 4.0, 0.4), f, True, EPS_FLAT) == INSUFFICIENT
    assert verdict(row("real", 8.0, 1.0, var=0.0), f, True, EPS_FLAT) == INSUFFICIENT   # flat-scene abstain
    assert verdict(row("real", 8.0, 1.0, var=0.0), f, False, EPS_FLAT) == PASSED        # not applied to geometry-only
    assert verdict(row("real", 8.0, 1.0, gate=False), f, False, EPS_FLAT) == INSUFFICIENT


@pytest.mark.parametrize("residual", [2776.9, float("nan"), float("inf"), -1.0, None])
def test_unphysical_residual_abstains_even_if_an_older_row_passed_quality(residual):
    f = Fusion(0.5, 6.0, 0.3, 0.6)
    for use_depth in (True, False):
        assert verdict(row("real", residual, 0.9), f, use_depth, EPS_FLAT) == INSUFFICIENT


def test_sane_border_leakage_matches_android_and_precedes_correlation():
    f = Fusion(0.5, 6.0, 0.3, 0.6)
    claim = row("replay", 0.5, None) | {"r_h_border": 5.0, "border_homography_sane": True}
    assert verdict(claim, f, True, EPS_FLAT) == RECAPTURE
    assert verdict(claim | {"depth_variance": 0.0}, f, True, EPS_FLAT) == RECAPTURE   # decided before the depth gates
    assert verdict(claim | {"border_homography_sane": False}, f, True, EPS_FLAT) == INSUFFICIENT
    assert verdict(claim, f, False, EPS_FLAT) == RECAPTURE                            # a geometry gate: no depth needed
    assert verdict(claim | {"r_h_roi": 3.0}, f, False, EPS_FLAT) == INSUFFICIENT     # ROI above the planar ceiling: scored
    assert evaluate([row("real", 5.0, 0.8), claim], f, True, EPS_FLAT)["replay_caught_rate"] == 1.0


def test_calibration_uses_only_the_rows_it_is_given():
    cal = [row("real", 30.0, 0.8), row("real", 25.0, 0.7), row("replay", 0.1, 0.1), row("replay", 0.2, 0.0)]
    test = [row("real", 20.0, 0.6), row("replay", 0.1, 0.05), row("replay", 15.0, 0.9)]
    fusion = calibrate(cal, True, EPS_FLAT)
    m = evaluate(test, fusion, True, EPS_FLAT)
    assert m["far"] == pytest.approx(0.5)  # the hard held-out replay is NOT hidden by tuning on it
    assert m["legit_pass_rate"] == 1.0
    assert m["latency_median_ms"] == 500.0


def test_calibration_far_target_zero_blocks_calibration_replays():
    cal = [row("real", 10.0, 0.3), row("real", 20.0, 0.9), row("replay", 12.0, 0.4), row("replay", 0.0, 0.0)]
    fusion = calibrate(cal, False, EPS_FLAT)
    assert evaluate(cal, fusion, False, EPS_FLAT)["far"] == 0.0


def test_spearman_known_values():
    x = np.arange(20.0)
    assert spearman_rho(x, x**3) == pytest.approx(1.0)
    assert spearman_rho(x, -x) == pytest.approx(-1.0)
    assert spearman_rho(x, np.ones(20)) is None  # degenerate -> abstain, as Kotlin Spearman.rho == null
    assert spearman_rho(x[:1], x[:1]) is None


def test_sample_depth_is_bilinear_and_resolution_independent():
    depth = np.tile(np.linspace(0, 1, 100, dtype=np.float32), (50, 1))  # ramp in x
    pts = np.array([[0.0, 10.0], [319.5, 10.0], [639.0, 10.0]])
    s = sample_depth(depth, pts, (640, 480))
    assert s[0] < s[1] < s[2] and s[1] == pytest.approx(0.5, abs=0.02)


def test_normalize_depth_is_affine_invariant():
    d = np.random.default_rng(0).random((40, 40)).astype(np.float32)
    assert np.allclose(normalize_depth(d), normalize_depth(3.0 * d + 7.0), atol=1e-4)


def test_layered_scene_correlates_with_oracle_depth(make_clip, geometry):
    """Real layered scene: perceived depth (oracle 1/z) must rank-correlate with measured parallax."""
    _, _, layers = make_clip("layered")
    g = geometry("layered")
    rho, var = depth_signals(lambda _: oracle_inverse_depth(layers), np.zeros((SIZE[1], SIZE[0], 3), np.uint8),
                             g.p0_roi, g.trans_mag)
    assert rho > 0.8 and var > EPS_FLAT


def test_replay_of_3d_photo_decorrelates(make_clip, geometry):
    """Planar replay: the 'AI' sees depth in the picture, but physical flow is uniform -> rho ~ 0."""
    _, _, layers = make_clip("layered", seed=3)
    g = geometry("planar")
    rho, var = depth_signals(lambda _: oracle_inverse_depth(layers), np.zeros((SIZE[1], SIZE[0], 3), np.uint8),
                             g.p0_roi, g.trans_mag)
    assert abs(rho) < 0.3 and var > EPS_FLAT


def test_degenerate_correlation_abstains_in_the_depth_configuration_only():
    f = Fusion(0.5, 8.0, 0.2, 0.6)
    degenerate = row("real", 8.0, None)
    assert verdict(degenerate, f, True, EPS_FLAT) == INSUFFICIENT
    assert verdict(degenerate, f, False, EPS_FLAT) == PASSED


def test_depth_input_keeps_aspect_on_the_patch_grid():
    assert depth_input_size(480, 640, 252) == (252, 336)  # android-app DepthPreprocessorTest
    assert all(s % 14 == 0 for s in depth_input_size(720, 1280, 252) + depth_input_size(641, 479, 252))


def test_flat_depth_map_triggers_abstention(geometry):
    g = geometry("planar")
    flat = lambda _: np.full((SIZE[1], SIZE[0]), 0.5, np.float32) + np.random.default_rng(0).normal(0, 1e-4, (SIZE[1], SIZE[0]))
    _, var = depth_signals(flat, np.zeros((SIZE[1], SIZE[0], 3), np.uint8), g.p0_roi, g.trans_mag)
    assert var < EPS_FLAT
    assert verdict({"gate_pass": True, "depth_variance": var, "rho_s": 0.0, "r_h_roi": 9.0},
                   Fusion(0.5, 8.0, 0.2, 0.6), True, EPS_FLAT) == INSUFFICIENT


def test_process_clip_row_schema_and_skip_depth_on_gate_failure(make_clip):
    video, gyro, layers = make_clip("layered")
    calls = []

    def fake(frame):
        calls.append(1)
        return oracle_inverse_depth(layers)

    r = process_clip(ClipSpec("SYNTHETIC_x", video, gyro, "real", "d", "s", "test", True), fake)
    assert r["gate_pass"] and r["rho_s"] > 0.8 and r["depth_ms"] > 0 and r["synthetic"] and len(calls) == 1
    rot_video, rot_gyro, _ = make_clip("layered", sweep_m=0.0, yaw_total=0.12)
    bad = process_clip(ClipSpec("SYNTHETIC_rot", rot_video, rot_gyro), fake)
    assert not bad["gate_pass"] and bad["rho_s"] is None and len(calls) == 1
