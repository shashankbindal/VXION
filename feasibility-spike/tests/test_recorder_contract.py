"""The Android recorder's clips folder (golden copy in ../contracts/recorder, written by android-app's
RecorderContractTest) must load through the extractor's own readers."""
from __future__ import annotations

from pathlib import Path

import numpy as np
import pytest
from scipy.spatial.transform import Rotation

import extract_flow_depth
from vixion_spike.flow import intrinsics
from vixion_spike.gyro import load_gyro, rotation_between
from vixion_spike.pipeline import hfov_from_camera_info, read_manifest

RECORDER = Path(__file__).resolve().parents[2] / "contracts" / "recorder"


def test_manifest_rows_resolve_to_clip_specs():
    real, replay = read_manifest(RECORDER / "manifest.csv")
    assert (real.clip_id, real.label, real.split, real.scene) == ("real_01", "real", "calibration", "desk_ mug")
    assert real.video == RECORDER / "real_01.mp4" and real.gyro == RECORDER / "real_01.csv"
    assert (replay.label, replay.split, replay.gyro) == ("replay", "test", None)  # no gyro -> flagged RANSAC fallback


def test_sanity_manifest_is_readable_but_unlabelled():
    (spec,) = read_manifest(RECORDER / "sanity_manifest.csv")
    assert spec.label is None and spec.split is None and spec.scene == "sanity_rotation"
    assert spec.gyro == RECORDER / "sanity_rotation_01.csv"


def test_gyro_csv_integrates_with_the_android_to_camera_axis_map():
    t, omega = load_gyro(RECORDER / "real_01.csv")
    assert t[0] == 0.0 and np.all(np.diff(t) > 0)
    np.testing.assert_allclose(omega[0], [0.0, -0.5, -0.2], atol=1e-6)  # device (x, y, z) -> camera (x, -y, -z)
    # Orientation after 1 s is exp(omega * 1 s); R_0N is its transpose.
    R_0N = rotation_between(t, omega, 0.0, 1.0)
    np.testing.assert_allclose(Rotation.from_matrix(R_0N.T).as_rotvec(), [0.0, -0.5, -0.2], atol=1e-6)


def test_camera_info_hfov_is_the_app_analysis_frame_fov():
    hfov = hfov_from_camera_info(RECORDER / "camera_info.json")
    # 4:3 video spans the whole 6.4 x 4.8 mm sensor: the portrait width is the 4.8 mm short side.
    np.testing.assert_allclose(hfov, np.degrees(2 * np.arctan(4.8 / (2 * 5.0))))
    # In the 480x640 analysis frame this is the app's CameraIntrinsics.fromPhysical focal length.
    np.testing.assert_allclose(intrinsics(480, 640, hfov)[0, 0], 5.0 / 6.4 * 640)


def test_camera_info_without_hfov_is_rejected(tmp_path):
    info = tmp_path / "camera_info.json"
    info.write_text('{"camera": {"video_size_px": [1440, 1080], "hfov_portrait_deg": null}, "clips": {}}', encoding="utf-8")
    with pytest.raises(ValueError, match="hfov_portrait_deg"):
        hfov_from_camera_info(info)


def test_sixteen_by_nine_recordings_are_refused(tmp_path):
    info = tmp_path / "camera_info.json"
    info.write_text('{"camera": {"video_size_px": [1920, 1080], "hfov_portrait_deg": 39.6}, "clips": {}}', encoding="utf-8")
    with pytest.raises(ValueError, match="not 4:3"):
        hfov_from_camera_info(info)


def test_cli_feeds_camera_info_hfov_into_params(tmp_path, monkeypatch):
    seen = []
    monkeypatch.setattr(extract_flow_depth, "process_clip", lambda spec, depth, roi, params, **kw: seen.append(params.hfov_deg) or
                        {"clip_id": spec.clip_id, "gate_reason": "ok", "r_h_roi": 1.0, "rho_s": None})
    extract_flow_depth.main(["--video", str(tmp_path / "clip.mp4"), "--camera-info", str(RECORDER / "camera_info.json"),
                             "--out", str(tmp_path / "rows.jsonl")])
    assert seen == [pytest.approx(hfov_from_camera_info(RECORDER / "camera_info.json"))]
