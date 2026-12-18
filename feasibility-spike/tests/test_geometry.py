"""Math checks on SYNTHETIC clips: planar -> r_H~0, layered -> r_H>>0, rotation-only -> gate rejects."""
from __future__ import annotations

import cv2
import numpy as np
import pytest
from scipy.spatial.transform import Rotation

from vixion_spike.config import DEFAULT_ROI, Params
from vixion_spike.flow import estimate_rotation_ransac, intrinsics, project
from vixion_spike.gyro import rotation_between
from vixion_spike.sweep import select_sweep
from vixion_spike.video import Clip, to_analysis_frame


def test_planar_scene_has_near_zero_residual(geometry):
    g = geometry("planar")
    assert g.gate_pass, g.gate_reason
    assert g.r_roi < 0.5


def test_layered_scene_has_large_residual(geometry):
    g = geometry("layered")
    assert g.gate_pass, g.gate_reason
    assert g.r_roi > 3.0


def test_layered_and_planar_are_separated(geometry):
    assert geometry("layered").r_roi > 5 * geometry("planar").r_roi


def test_screen_on_desk_flags_border_residual(geometry):
    g = geometry("screen_on_desk")
    assert g.r_roi < 1.0 < g.r_border


def test_rotation_only_is_rejected_with_gyro(geometry):
    g = geometry("layered", sweep_m=0.0, yaw_total=0.12)
    assert g.rotation_source == "gyro"
    assert not g.gate_pass and g.gate_reason == "insufficient_translation"


def test_rotation_only_is_rejected_by_ransac_fallback(geometry):
    g = geometry("layered", use_gyro=False, sweep_m=0.0, yaw_total=0.12)
    assert g.rotation_source == "ransac_fallback"
    assert not g.gate_pass and g.gate_reason == "insufficient_translation"


def test_gyro_cancels_rotation_during_a_sweep(geometry):
    """Sweep + yaw: translation magnitude with the gyro must match the no-yaw sweep."""
    plain = geometry("layered", sweep_m=0.10)
    rotated = geometry("layered", sweep_m=0.10, yaw_total=0.10)
    assert abs(rotated.trans_px - plain.trans_px) < 0.35 * plain.trans_px
    assert rotated.r_roi > 3.0


def test_static_clip_is_rejected(geometry):
    assert geometry("layered", sweep_m=0.0).gate_reason == "insufficient_translation"


def test_ransac_rotation_recovers_known_rotation():
    K = intrinsics(640, 480, 65.0)
    rng = np.random.default_rng(1)
    p0 = rng.uniform([50, 50], [590, 430], (200, 2))
    R_true = np.array([[np.cos(0.08), 0, np.sin(0.08)], [0, 1, 0], [-np.sin(0.08), 0, np.cos(0.08)]])
    pN = project(K @ R_true @ np.linalg.inv(K), p0)
    pN[:40] += rng.uniform(-30, 30, (40, 2))  # outliers
    R = estimate_rotation_ransac(p0, pN, K, Params())
    assert np.allclose(R, R_true, atol=2e-3)


def test_gyro_integration_matches_constant_rate():
    t = np.linspace(0, 2, 401)
    omega = np.tile([0.0, 0.1, 0.0], (len(t), 1))
    R = rotation_between(t, omega, 0.2, 1.2)  # 0.1 rad over 1 s about y, returned as R_0N (inverse of orientation)
    expected = np.array([[np.cos(0.1), 0, -np.sin(0.1)], [0, 1, 0], [np.sin(0.1), 0, np.cos(0.1)]])
    assert np.allclose(R, expected, atol=1e-6)


def test_gyro_time_outside_the_samples_holds_the_nearest_rate():
    """Same policy as android-app GyroMath.integrate: the window 0-1 s overhangs samples covering 0.2-0.4 s."""
    t = np.array([0.2, 0.4])
    omega = np.tile([1.0, 0.0, 0.0], (2, 1))
    assert np.isclose(Rotation.from_matrix(rotation_between(t, omega, 0.0, 1.0)).magnitude(), 1.0)
    assert np.allclose(rotation_between(t, omega, 0.5, 0.5), np.eye(3))


def test_frames_are_area_resampled_to_the_analysis_frame_and_16_9_is_refused():
    params = Params()
    frame = np.full((1440, 1080, 3), 200, np.uint8)
    assert to_analysis_frame(frame, params).shape == (640, 480, 3)
    with pytest.raises(ValueError, match="portrait"):
        to_analysis_frame(np.zeros((1920, 1080, 3), np.uint8), params)
    with pytest.raises(ValueError, match="portrait"):
        to_analysis_frame(np.zeros((1080, 1440, 3), np.uint8), params)  # landscape 4:3 is not the app's frame


def _clip(n: int, fps: float, sharp: bool = True, motion_from: int | None = None, px_per_frame: int = 1) -> Clip:
    """Textured frames, static until frame ``motion_from`` and then shifted sideways ``px_per_frame`` each frame."""
    rng = np.random.default_rng(0)
    width = 480 + n * px_per_frame + 8
    base = cv2.GaussianBlur(rng.integers(0, 256, (640, width), dtype=np.uint8), (3, 3), 0)
    gray = []
    for i in range(n):
        if not sharp:
            gray.append(np.full((640, 480), 128, np.uint8))
            continue
        off = 0 if motion_from is None else max(0, i - motion_from) * px_per_frame
        gray.append(np.ascontiguousarray(base[:, off:off + 480]))
    return Clip([np.dstack([g] * 3) for g in gray], gray, np.arange(n) / fps)


def test_sweep_automatically_finishes_at_the_target_after_the_minimum():
    params = Params()
    t = np.linspace(0, 8, 1601)
    omega = np.zeros((len(t), 3))
    omega[t < 0.5, 1] = 1.0  # tilt prevents an early keyframe
    fps, motion_from = 30.0, 30
    clip = _clip(150, fps, motion_from=motion_from)
    sweep = select_sweep(clip, DEFAULT_ROI, params, (t, omega))
    assert not isinstance(sweep, str)
    assert sweep.times[0] > 0.5
    t_motion = (motion_from + 10) / fps  # first shift above 9.6 px
    assert sweep.times[-1] == pytest.approx(t_motion + params.sweep_duration_s)
    assert sweep.times[-1] < clip.times[-1]


def test_sweep_guide_does_not_count_matching_gyro_rotation_as_sideways_motion():
    params = Params()
    fps, motion_from, frames = 10.0, 10, 70
    clip = _clip(frames, fps, motion_from=motion_from)
    f = 0.5 * params.analysis_width / np.tan(np.deg2rad(params.hfov_deg) / 2)
    t = np.arange(frames * 10) / (fps * 10)
    omega = np.zeros((len(t), 3))
    # The image shift is the same as a slow turn near the principal point; gyro cancels its median.
    omega[t >= motion_from / fps, 1] = fps / f
    assert select_sweep(clip, DEFAULT_ROI, params, (t, omega)) == "no_lateral_motion"


def test_sweep_accepts_a_manual_finish_before_the_target():
    clip = _clip(67, 12.0, motion_from=12)
    sweep = select_sweep(clip, DEFAULT_ROI, Params(), None)
    assert not isinstance(sweep, str)
    assert sweep.times[-1] == clip.times[-1]


def test_sweep_stops_at_the_automatic_cap():
    params = Params(slide_target_frac=0.4)
    fps, motion_from = 10.0, 10
    clip = _clip(115, fps, motion_from=motion_from)
    sweep = select_sweep(clip, DEFAULT_ROI, params, None)
    assert not isinstance(sweep, str)
    assert sweep.times[-1] == pytest.approx((motion_from + 10) / fps + params.max_sweep_duration_s)
    assert sweep.times[-1] < clip.times[-1]


def test_sweep_motion_violation_fraction_reaches_geometry_gate():
    from vixion_spike.flow import analyze_geometry

    params = Params(max_flow_roi_widths_per_s=0.01)
    clip = _clip(67, 12.0, motion_from=12)
    sweep = select_sweep(clip, DEFAULT_ROI, params, None)
    assert not isinstance(sweep, str)
    assert sweep.gate_violation_fraction > params.max_gate_violation_fraction
    assert analyze_geometry(sweep, DEFAULT_ROI, params, np.eye(3)).gate_reason == "too_many_gate_violations"


def test_recovery_remeasures_reverse_fit_using_all_original_pairs(monkeypatch):
    from vixion_spike import flow

    raw = np.array([(x, y) for x in (120., 180., 240., 300.) for y in (180., 250., 340., 400.)])
    raw_forward = np.array([[1., 0., -30.], [0., 1., 0.], [0., 0., 1.]])
    rotation = np.array([[1., 0., 8.], [0., 1., 0.], [0., 0., 1.]])
    dst = flow.project(raw_forward, raw)
    dst[-1, 1] += 16.0  # outside the RANSAC threshold, but retained in the reported residual
    src = flow.project(rotation, raw)
    degenerate = np.diag([1., 0.01, 1.])
    models = iter((degenerate, None, np.linalg.inv(raw_forward)))
    monkeypatch.setattr(flow, "fit_homography", lambda *_: next(models))
    residual, stats, method = flow.fit_with_stats(raw, src, dst, (120., 160., 360., 480.), 480, 640, Params(), rotation)
    assert stats.inliers == 15 and stats.points == 16
    assert residual == pytest.approx(1.0)
    assert method == "image_reverse"

    models = iter((degenerate, None, np.diag([1., 100., 1.])))
    monkeypatch.setattr(flow, "fit_homography", lambda *_: next(models))
    residual, stats, method = flow.fit_with_stats(raw, src, dst, (120., 160., 360., 480.), 480, 640, Params(), rotation)
    assert method == "derotated_forward"
    assert not flow.homography_sane(residual, stats, 480, 640, Params())


def test_sweep_stops_on_irrecoverable_track_loss():
    clip = _clip(70, 10.0, motion_from=10)
    for frame in clip.gray[25:]:
        frame[:] = 128
    assert select_sweep(clip, DEFAULT_ROI, Params(), None) == "lost_item_tracking"


def test_sweep_failures_mirror_the_app():
    params = Params()
    fps = 30.0
    still = int((params.motion_start_timeout_s + 1.0) * fps)
    assert select_sweep(_clip(still, fps), DEFAULT_ROI, params, None) == "no_lateral_motion"
    assert select_sweep(_clip(60, fps, motion_from=5), DEFAULT_ROI, params, None) == "sweep_incomplete"
    assert select_sweep(_clip(10, fps, sharp=False), DEFAULT_ROI, params, None) == "no_steady_keyframe"


# --- homography sanity (android-app FusionEngine.homographySane / DEGENERATE_HOMOGRAPHY) ---

def _sane_stats(**kw):
    from vixion_spike.flow import HomographyStats
    base = dict(inliers=40, points=60, area_scale=1.02, min_corner_w=0.97, corner_outside_px=0.0, max_local_distortion=2.0)
    return HomographyStats(**(base | kw))


def test_device_residual_of_2776_px_is_degenerate():
    """Real moto g86 sweep (claim "202"): r_H = 2776.9 px on a 480x640 frame used to pass as maximal 3-D evidence."""
    from vixion_spike.flow import homography_sane
    p = Params()
    assert not homography_sane(2776.9, _sane_stats(), 480, 640, p)


def test_residual_bound_is_a_fraction_of_the_frame_diagonal():
    from vixion_spike.flow import homography_sane
    p = Params()
    bound = p.max_residual_diag_frac * np.hypot(480, 640)
    assert bound == pytest.approx(100.0)
    assert homography_sane(bound, _sane_stats(), 480, 640, p)
    assert not homography_sane(bound + 0.01, _sane_stats(), 480, 640, p)
    assert not homography_sane(float("nan"), _sane_stats(), 480, 640, p)
    assert not homography_sane(float("inf"), _sane_stats(), 480, 640, p)
    assert not homography_sane(5.0, None, 480, 640, p)


@pytest.mark.parametrize("bad", [dict(inliers=7), dict(inliers=8, points=200), dict(area_scale=-0.5),
                                 dict(max_local_distortion=10.11), dict(max_local_distortion=float("inf")),
                                 dict(area_scale=0.2), dict(area_scale=4.5), dict(area_scale=float("nan")),
                                 dict(min_corner_w=0.0), dict(min_corner_w=-0.3), dict(corner_outside_px=200.01),
                                 dict(corner_outside_px=float("inf"))])
def test_each_fit_sanity_check_rejects_on_its_own(bad):
    from vixion_spike.flow import homography_sane
    assert not homography_sane(5.0, _sane_stats(**bad), 480, 640, Params())


def test_stats_detect_a_region_mapped_through_infinity():
    from vixion_spike.flow import homography_stats
    H = np.array([[1.0, 0, 0], [0, 1.0, 0], [-0.01, 0, 3.0]])  # w = 0 on the line x = 300, inside the ROI
    src = np.array([[150.0, 200.0], [200.0, 300.0], [250.0, 400.0], [330.0, 450.0]])
    st = homography_stats(H, src, src, 2.0, (120.0, 160.0, 360.0, 480.0), 480, 640)
    assert st.min_corner_w < 0 and st.corner_outside_px == float("inf")


def test_synthetic_scenes_pass_the_sanity_gate(geometry):
    for kind in ("planar", "layered"):
        g = geometry(kind)
        assert g.gate_pass and g.roi_stats is not None, (kind, g.gate_reason, g.roi_stats)
