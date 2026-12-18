"""Golden geometry/depth/fusion vectors for the Kotlin port, from a SYNTHETIC sweep tracked by the Python pipeline.

android-app GeometryVectorsTest feeds the stored inputs (tracks, gyro samples, fitted homographies, a raw depth map)
through the pure-Kotlin code and must reproduce the stored outputs; tests/test_geometry_contract.py checks the Python
side reproduces them too. OpenCV steps (corner detection, LK, RANSAC fit) cannot run in a JVM unit test, so they are
inputs here, not outputs.

python -m synth.geometry_vectors --out ../contracts/geometry_vectors.json
"""
from __future__ import annotations

import argparse
import json
from dataclasses import replace
from pathlib import Path
from typing import Any

import cv2
import numpy as np

from vixion_spike.config import DEFAULT_ROI, Params
from vixion_spike.depth import normalize_depth, sample_depth, spearman_rho
from vixion_spike.flow import (_in_box, analyze_geometry, detect_keypoints, fit_homography, homography_sane,
                               homography_stats, intrinsics, project, roi_box, symmetric_transfer, track_keypoints)
from vixion_spike.gyro import rotation_between
from vixion_spike.scoring import Fusion, fused_score, verdict
from vixion_spike.video import Clip

from .scenes import make_scene, oracle_inverse_depth, render_frame

FOCAL_MM, SENSOR_LONG_MM = 5.0, 6.4          # moto g86 power main camera (camera_info.json)
N_FRAMES, FPS, SWEEP_M, YAW_RAD = 30, 30.0, 0.08, 0.04
FUSION = Fusion(w1=0.5, r_sat=8.0, tau_low=0.3, tau_high=0.6)
DEPTH_MAP_SIZE = (24, 32)                    # (w, h): a small portrait raw map keeps the file reviewable
# Synthetic reproduction of how a near-singular fit can inflate backward transfer error. The original phone fit matrix
# is unavailable.
DEGENERATE_H = np.array([[1.0, 0.0, 0.0], [0.5, 0.02, 150.0], [0.0, 0.0, 1.0]])


def analysis_hfov_deg(params: Params) -> float:
    """HFOV of the analysis frame under android-app CameraIntrinsics.fromPhysical (long side spans the sensor's)."""
    f_px = FOCAL_MM / SENSOR_LONG_MM * max(params.analysis_width, params.analysis_height)
    return float(np.degrees(2 * np.arctan(params.analysis_width / (2 * f_px))))


def _gyro(duration_s: float) -> tuple[np.ndarray, np.ndarray]:
    """Camera-frame yaw samples at 200 Hz that start after the first frame and stop before the last one, so both
    ends of the window exercise the hold-nearest-rate policy."""
    t_ns = np.arange(4_000_000, int(duration_s * 1e9) - 12_000_000, 5_000_000, dtype=np.int64)
    omega = np.zeros((len(t_ns), 3))
    omega[:, 1] = -YAW_RAD / duration_s * (1 + 0.2 * np.sin(np.linspace(0, np.pi, len(t_ns))))  # non-constant rate
    return t_ns, omega


def _floats(a: np.ndarray) -> list:
    return np.asarray(a, np.float64).tolist()


def _stats(stats) -> dict[str, Any]:
    return {"inliers": stats.inliers, "points": stats.points, "area_scale": stats.area_scale,
            "min_corner_w": stats.min_corner_w, "corner_outside_px": stats.corner_outside_px,
            "max_local_distortion": stats.max_local_distortion}


def build() -> dict[str, Any]:
    params = replace(Params(), hfov_deg=analysis_hfov_deg(Params()))
    w, h = params.analysis_width, params.analysis_height
    layers = make_scene("layered", seed=5)
    bgr = [render_frame(layers, SWEEP_M * i / (N_FRAMES - 1), YAW_RAD * i / (N_FRAMES - 1)) for i in range(N_FRAMES)]
    times = np.arange(N_FRAMES) / FPS
    clip = Clip(bgr, [cv2.cvtColor(f, cv2.COLOR_BGR2GRAY) for f in bgr], times)

    t_ns, omega = _gyro(float(times[-1]))
    window_ns = (0, int(round(times[-1] * 1e9)))
    R_0N = rotation_between(t_ns / 1e9, omega, window_ns[0] / 1e9, window_ns[1] / 1e9)

    K = intrinsics(w, h, params.hfov_deg)
    p0, pN = track_keypoints(clip.gray, detect_keypoints(clip.gray[0], DEFAULT_ROI, params), params)
    h_rot = K @ R_0N @ np.linalg.inv(K)
    derotated = project(h_rot, p0)
    box = roi_box(DEFAULT_ROI, w, h)
    in_roi = _in_box(p0, box)
    H_roi = fit_homography(derotated[in_roi], pN[in_roi], params)
    border = ~in_roi
    H_border = fit_homography(derotated[border], pN[border], params) if border.sum() >= params.min_border_keypoints else None

    geo = analyze_geometry(clip, DEFAULT_ROI, params, R_0N)
    assert geo.gate_pass, geo.gate_reason  # the vector must exercise the scored path

    rng = np.random.default_rng(0)
    raw = cv2.resize(oracle_inverse_depth(layers), DEPTH_MAP_SIZE, interpolation=cv2.INTER_AREA)
    raw = (raw + rng.normal(0, 0.01, raw.shape)).astype(np.float32)
    normalized = normalize_depth(raw)
    d_ai = sample_depth(normalized, geo.p0_roi, (w, h))
    rho = spearman_rho(d_ai, geo.trans_mag)
    row = {"gate_pass": True, "r_h_roi": geo.r_roi, "rho_s": rho, "depth_variance": float(np.var(d_ai))}

    frame_box = (0.0, 0.0, float(w), float(h))
    roi_stats = homography_stats(H_roi, derotated[in_roi], pN[in_roi], params.ransac_thresh_px, box, w, h, h_rot)
    border_stats = None if H_border is None else homography_stats(
        H_border, derotated[border], pN[border], params.ransac_thresh_px, frame_box, w, h, h_rot)
    assert homography_sane(geo.r_roi, roi_stats, w, h, params)
    r_deg = symmetric_transfer(DEGENERATE_H, derotated[in_roi], pN[in_roi])
    deg_stats = homography_stats(DEGENERATE_H, derotated[in_roi], pN[in_roi], params.ransac_thresh_px, box, w, h, h_rot)
    assert not homography_sane(r_deg, deg_stats, w, h, params)

    return {
        "description": "SYNTHETIC golden vectors written by feasibility-spike synth/geometry_vectors.py; asserted by "
                       "android-app GeometryVectorsTest and feasibility-spike tests/test_geometry_contract.py",
        "frame_px": [w, h],
        "optics": {"focal_length_mm": FOCAL_MM, "sensor_long_side_mm": SENSOR_LONG_MM},
        "K": _floats(K.ravel()),
        "gyro_camera_frame": {"timestamps_ns": t_ns.tolist(), "omega": _floats(omega)},
        "window_ns": list(window_ns),
        "R_0N": _floats(R_0N.ravel()),
        "roi_px": [int(round(v)) for v in box],
        "p0": _floats(p0), "pN": _floats(pN), "in_roi": in_roi.tolist(),
        "derotated": _floats(derotated),
        "h_roi": _floats(H_roi.ravel()), "h_border": None if H_border is None else _floats(H_border.ravel()),
        "h_roi_stats": _stats(roi_stats), "h_border_stats": None if border_stats is None else _stats(border_stats),
        "h_roi_sane": True,
        "phone_residual_regression": {"r_roi": 2776.9, "gate_reason": "degenerate_homography",
                                      "verdict": "INSUFFICIENT_EVIDENCE"},
        "degenerate_homography": {"h": _floats(DEGENERATE_H.ravel()), "r_roi": r_deg, "stats": _stats(deg_stats),
                                  "sane": False, "gate_reason": "degenerate_homography"},
        "r_roi": geo.r_roi, "r_border": geo.r_border, "trans_px": geo.trans_px, "trans_frac": geo.trans_frac,
        "n_roi": geo.n_roi, "quadrant_min": geo.quadrant_min, "gate_reason": geo.gate_reason,
        "depth": {"raw_size": list(DEPTH_MAP_SIZE), "raw": _floats(raw.ravel()), "normalized": _floats(normalized.ravel()),
                  "sampled": _floats(d_ai), "variance": row["depth_variance"], "rho": rho},
        "degenerate_spearman": {"ai": [0.1, 0.5, 0.9, 0.3], "phys": [2.0, 2.0, 2.0, 2.0], "rho": None},
        "fusion": {"w1": FUSION.w1, "r_sat": FUSION.r_sat, "tau_low": FUSION.tau_low, "tau_high": FUSION.tau_high,
                   "score": fused_score(rho, geo.r_roi, FUSION.w1, FUSION.r_sat),
                   "verdict": verdict(row, FUSION, True, params.eps_flat)},
    }


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--out", type=Path, default=Path(__file__).resolve().parents[2] / "contracts" / "geometry_vectors.json")
    args = p.parse_args(argv)
    args.out.write_text(json.dumps(build(), indent=1) + "\n", encoding="utf-8")
    print(f"SYNTHETIC geometry vectors written to {args.out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
