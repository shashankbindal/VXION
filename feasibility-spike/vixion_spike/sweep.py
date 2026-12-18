"""The app's sweep window applied to a recorded clip (android-app capture/SweepRecorder.kt).

The app waits for the first frame that is steady (gyro angular speed over the previous frame interval at most
``keyframe_max_angular_speed``; the very first frame has no interval, so it never qualifies; nothing in the first
``keyframe_warmup_s`` qualifies either, while the camera settles) and sharp (ROI Laplacian
variance at least ``keyframe_min_laplacian_var``) and takes it as the keyframe. It tracks from there and waits for the
user to start sliding. The motion start and guided stop use median horizontal motion after subtracting gyro rotation.
For clips without gyro, the guide uses observed horizontal image movement. If that has not happened once a
frame is more than the motion timeout after the keyframe, the sweep fails. It also stops when too few original tracks
remain for the coverage gates. After the minimum slide time, the window ends when it reaches the horizontal movement
target, the user finishes (the end of the recording), or the maximum time is reached.
"""
from __future__ import annotations

from typing import Literal

import cv2
import numpy as np
from scipy.spatial.transform import Rotation

from .config import ROI, Params
from .flow import _in_box, detect_keypoints, intrinsics, project, roi_box
from .gyro import rotation_between
from .video import Clip

Gyro = tuple[np.ndarray, np.ndarray]  # (timestamps_s, omega_camera[N,3])
SweepFailure = Literal["no_steady_keyframe", "no_lateral_motion", "lost_item_tracking", "sweep_incomplete"]


def laplacian_variance(gray: np.ndarray, roi: ROI) -> float:
    """Variance of the CV_16S Laplacian over the ROI, as Imgproc.Laplacian + meanStdDev on the device."""
    h, w = gray.shape
    x0, y0, x1, y1 = (int(round(v)) for v in roi_box(roi, w, h))
    return float(np.var(cv2.Laplacian(gray[y0:y1, x0:x1], cv2.CV_16S)))


def _angular_speed(gyro: Gyro | None, t0: float, t1: float) -> float:
    if gyro is None or t1 <= t0:
        return 0.0  # no gyro (RANSAC-fallback clips): only the blur gate can apply
    return float(np.linalg.norm(Rotation.from_matrix(rotation_between(*gyro, t0, t1)).as_rotvec())) / (t1 - t0)


def _tracking_viable(quadrants: np.ndarray, params: Params) -> bool:
    """Lost keyframe tracks cannot return to the sweep. Reuse the existing fusion coverage minimums."""
    return len(quadrants) >= params.min_roi_keypoints and bool(
        (np.bincount(quadrants, minlength=4) >= params.min_quadrant_keypoints).all()
    )


def _track_sweep(clip: Clip, k: int, pts: np.ndarray, quadrants: np.ndarray, params: Params,
                 gyro: Gyro | None, roi_width: float) -> Clip | SweepFailure:
    gray, times = clip.gray, clip.times
    h, w = gray[k].shape
    p0, cur = pts, pts.copy()
    lk = dict(winSize=(params.lk_window,) * 2, maxLevel=params.lk_levels)
    motion_time = None
    slide_frames = violations = 0
    K = intrinsics(w, h, params.hfov_deg)
    Kinv = np.linalg.inv(K)
    rotation = np.eye(3)
    for j in range(k + 1, len(gray)):
        nxt, st, _ = cv2.calcOpticalFlowPyrLK(gray[j - 1], gray[j], cur.reshape(-1, 1, 2), None, **lk)
        back, st_b, _ = cv2.calcOpticalFlowPyrLK(gray[j], gray[j - 1], nxt, None, **lk)
        nxt, back = nxt.reshape(-1, 2), back.reshape(-1, 2)
        ok = (st.ravel() == 1) & (st_b.ravel() == 1)
        ok &= np.linalg.norm(back - cur, axis=1) < params.fb_thresh_px
        ok &= _in_box(nxt, (0, 0, w, h))
        tracked = nxt[ok]
        dt = times[j] - times[j - 1]
        step_px = float(np.linalg.norm(tracked - cur[ok], axis=1).mean()) if len(tracked) else 0.0
        flow_speed = step_px / (dt * roi_width) if dt > 0 else 0.0
        p0, cur, quadrants = p0[ok], tracked, quadrants[ok]
        if not _tracking_viable(quadrants, params):
            return "lost_item_tracking"

        angular_speed = 0.0
        if gyro is not None:
            step = rotation_between(*gyro, times[j - 1], times[j])
            angular_speed = float(np.arccos(np.clip((np.trace(step) - 1) / 2, -1, 1))) / dt if dt > 0 else 0.0
            rotation = step @ rotation
            reference = project(K @ rotation @ Kinv, p0, camera_rays=True)
        else:
            reference = p0
        displacement = abs(float(np.median(cur[:, 0] - reference[:, 0])))
        if motion_time is None:
            if displacement >= params.motion_start_frac * w:
                motion_time = times[j]
            elif times[j] - times[k] > params.motion_start_timeout_s:
                return "no_lateral_motion"
        if motion_time is not None:
            slide_frames += 1
            violations += (angular_speed > params.keyframe_max_angular_speed or flow_speed > params.max_flow_roi_widths_per_s)
            elapsed = times[j] - motion_time
            if elapsed + 1e-9 >= params.sweep_duration_s and (
                displacement >= params.slide_target_frac * w
                or elapsed + 1e-9 >= params.max_sweep_duration_s
                or j == len(gray) - 1
            ):
                return clip.window(k, j + 1, gate_violation_fraction=violations / slide_frames)

    return "no_lateral_motion" if motion_time is None else "sweep_incomplete"


def select_sweep(clip: Clip, roi: ROI, params: Params, gyro: Gyro | None) -> Clip | SweepFailure:
    """The keyframe and sweep frames the app would have used, or why it would not have completed a sweep."""
    times = clip.times
    h, w = clip.gray[0].shape
    box = tuple(float(round(v)) for v in roi_box(roi, w, h))
    x0, y0, x1, y1 = box
    cx, cy = (x0 + x1) / 2, (y0 + y1) / 2
    saw_sharp_keyframe = False
    for k in range(1, len(clip.gray)):
        since_start = times[k] - times[0]
        if since_start > params.keyframe_timeout_s:
            break
        if since_start < params.keyframe_warmup_s:
            continue
        if (_angular_speed(gyro, times[k - 1], times[k]) > params.keyframe_max_angular_speed
                or laplacian_variance(clip.gray[k], roi) < params.keyframe_min_laplacian_var):
            continue
        saw_sharp_keyframe = True
        pts = detect_keypoints(clip.gray[k], roi, params)
        pts = pts[_in_box(pts, box)]
        quadrants = (pts[:, 0] >= cx).astype(int) + 2 * (pts[:, 1] >= cy).astype(int)
        if _tracking_viable(quadrants, params):
            return _track_sweep(clip, k, pts, quadrants, params, gyro, x1 - x0)

    return "lost_item_tracking" if saw_sharp_keyframe else "no_steady_keyframe"
