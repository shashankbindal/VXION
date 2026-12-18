"""Shi-Tomasi + pyramidal LK tracking, rotation cancellation, RANSAC homography residuals, quality gates."""
from __future__ import annotations

from dataclasses import dataclass
from typing import Literal

import cv2
import numpy as np

from .config import ROI, Params
from .video import Clip

RotationSource = Literal["gyro", "ransac_fallback"]


@dataclass(frozen=True, slots=True)
class Geometry:
    rotation_source: RotationSource
    p0_roi: np.ndarray          # (M,2) ROI keypoints in the keyframe
    trans_mag: np.ndarray       # (M,) |f_trans| per ROI keypoint (physical inverse-depth proxy), px
    n_roi: int
    quadrant_min: int
    trans_px: float             # median |f_trans| over ROI keypoints
    trans_frac: float           # trans_px / frame width
    r_roi: float | None         # r_H^ROI (px)
    r_border: float | None      # r_H^border (px)
    gate_pass: bool
    gate_reason: str            # "ok" | "too_few_keypoints" | "poor_coverage" | "insufficient_translation" |
                                # "homography_failed" | "degenerate_homography"
    roi_stats: HomographyStats | None = None
    border_stats: HomographyStats | None = None
    roi_fit_method: str | None = None


@dataclass(frozen=True, slots=True)
class HomographyStats:
    """Sanity measurements of one fit (android-app fusion.HomographyStats / Residuals.homographyStats)."""
    inliers: int                # pairs with forward error |pi(H src) - dst| <= ransac_thresh_px (OpenCV's RANSAC rule)
    points: int
    area_scale: float           # det(H) / w_c^3 at the centre of the fitted region; negative = orientation flip
    min_corner_w: float         # min over region corners of w / w_c; <= 0 = the region maps through infinity
    corner_outside_px: float    # largest distance of a mapped region corner outside the frame; inf if unmappable
    max_local_distortion: float # max squared Frobenius norm / absolute determinant of the local Jacobian

    @property
    def inlier_frac(self) -> float:
        return self.inliers / self.points if self.points else 0.0


def intrinsics(width: int, height: int, hfov_deg: float) -> np.ndarray:
    f = 0.5 * width / np.tan(np.deg2rad(hfov_deg) / 2)
    return np.array([[f, 0, width / 2], [0, f, height / 2], [0, 0, 1]], dtype=np.float64)


def roi_box(roi: ROI, width: int, height: int) -> tuple[float, float, float, float]:
    x, y, w, h = roi
    return x * width, y * height, (x + w) * width, (y + h) * height


def _in_box(pts: np.ndarray, box: tuple[float, float, float, float]) -> np.ndarray:
    x0, y0, x1, y1 = box
    return (pts[:, 0] >= x0) & (pts[:, 0] < x1) & (pts[:, 1] >= y0) & (pts[:, 1] < y1)


def detect_keypoints(gray: np.ndarray, roi: ROI, params: Params) -> np.ndarray:
    """Shi-Tomasi corners: up to max_corners inside the ROI plus up to max_corners outside it."""
    h, w = gray.shape
    x0, y0, x1, y1 = (int(round(v)) for v in roi_box(roi, w, h))
    inside = np.zeros_like(gray)
    inside[y0:y1, x0:x1] = 255
    found = []
    for mask in (inside, cv2.bitwise_not(inside)):
        c = cv2.goodFeaturesToTrack(gray, params.max_corners, params.quality, params.min_distance, mask=mask)
        if c is not None:
            found.append(c.reshape(-1, 2))
    if not found:
        return np.empty((0, 2), np.float32)
    return np.concatenate(found).astype(np.float32)


def track_keypoints(gray: list[np.ndarray], pts: np.ndarray, params: Params) -> tuple[np.ndarray, np.ndarray]:
    """Track frame-to-frame with forward-backward check; return (p0, pN) of tracks alive in every frame."""
    lk = dict(winSize=(params.lk_window,) * 2, maxLevel=params.lk_levels)
    h, w = gray[0].shape
    p0, cur = pts.copy(), pts.copy()
    for a, b in zip(gray[:-1], gray[1:]):
        if len(cur) == 0:
            break
        nxt, st, _ = cv2.calcOpticalFlowPyrLK(a, b, cur.reshape(-1, 1, 2), None, **lk)
        back, st_b, _ = cv2.calcOpticalFlowPyrLK(b, a, nxt, None, **lk)
        nxt, back = nxt.reshape(-1, 2), back.reshape(-1, 2)
        ok = (st.ravel() == 1) & (st_b.ravel() == 1)
        ok &= np.linalg.norm(back - cur, axis=1) < params.fb_thresh_px
        ok &= _in_box(nxt, (0, 0, w, h))
        p0, cur = p0[ok], nxt[ok]
    return p0, cur


def project(H: np.ndarray, pts: np.ndarray, *, camera_rays: bool = False) -> np.ndarray:
    """Project an (N,2) array. Camera rotations require rays in front of the image plane."""
    q = pts @ H[:, :2].T + H[:, 2]
    depth = q[:, 2:3]
    valid = np.isfinite(depth) & ((depth if camera_rays else np.abs(depth)) >= 1e-12)
    return np.divide(q[:, :2], q[:, 2:3], out=np.full_like(q[:, :2], np.nan), where=valid)


def estimate_rotation_ransac(p0: np.ndarray, pN: np.ndarray, K: np.ndarray, params: Params) -> np.ndarray:
    """Fallback when no gyro: dominant global rotation R_0N by RANSAC over 2-point Kabsch fits.

    Cannot separate rotation from translation, so rows using it are flagged ``ransac_fallback``.
    """
    Kinv = np.linalg.inv(K)

    def bearings(p: np.ndarray) -> np.ndarray:
        b = np.c_[p, np.ones(len(p))] @ Kinv.T
        return b / np.linalg.norm(b, axis=1, keepdims=True)

    b0, bN = bearings(p0), bearings(pN)

    def kabsch(idx: np.ndarray) -> np.ndarray:
        U, _, Vt = np.linalg.svd(bN[idx].T @ b0[idx])
        return U @ np.diag([1, 1, np.linalg.det(U @ Vt)]) @ Vt

    def inliers(R: np.ndarray) -> np.ndarray:
        return np.linalg.norm(project(K @ R @ Kinv, p0, camera_rays=True) - pN, axis=1) < params.ransac_thresh_px

    rng = np.random.default_rng(params.seed)
    best = np.zeros(len(p0), bool)
    for _ in range(params.ransac_iters):
        mask = inliers(kabsch(rng.choice(len(p0), 2, replace=False)))
        if mask.sum() > best.sum():
            best = mask
    return kabsch(np.flatnonzero(best))


def fit_homography(src: np.ndarray, dst: np.ndarray, params: Params) -> np.ndarray | None:
    """RANSAC homography src -> dst (OpenCV on both sides: Calib3d/Geometry.findHomography on Android)."""
    if len(src) < 4:
        return None
    H, _ = cv2.findHomography(src, dst, cv2.RANSAC, params.ransac_thresh_px)
    return H


def symmetric_transfer(H: np.ndarray, src: np.ndarray, dst: np.ndarray) -> float:
    """Mean over all pairs of 0.5 * (|pi(H src) - dst| + |pi(H^-1 dst) - src|) in px (android-app Residuals)."""
    fwd = np.linalg.norm(project(H, src) - dst, axis=1)
    try:
        inverse = np.linalg.inv(H)
    except np.linalg.LinAlgError:
        return float("nan")
    bwd = np.linalg.norm(project(inverse, dst) - src, axis=1)
    return float(np.mean(0.5 * (fwd + bwd)))


def homography_residual(src: np.ndarray, dst: np.ndarray, params: Params) -> float | None:
    """Mean symmetric transfer error (px) of a RANSAC homography fitted to src -> dst."""
    H = fit_homography(src, dst, params)
    return None if H is None else symmetric_transfer(H, src, dst)


def homography_stats(H: np.ndarray, src: np.ndarray, dst: np.ndarray, thresh_px: float,
                     region: tuple[float, float, float, float], width: int, height: int,
                     source_transform: np.ndarray | None = None) -> HomographyStats:
    """Sanity measurements of H fitted to src -> dst over ``region`` (x0, y0, x1, y1), the box the sources came from."""
    H = np.asarray(H, np.float64)
    with np.errstate(divide="ignore", invalid="ignore"):
        fwd = np.linalg.norm(project(H, src) - dst, axis=1) if len(src) else np.empty(0)
    inliers = int(np.sum(fwd <= thresh_px))
    # The box is in keyframe coordinates, while the fit consumes rotation-compensated points.
    if source_transform is not None:
        H = H @ source_transform
    x0, y0, x1, y1 = region
    cx, cy = (x0 + x1) / 2, (y0 + y1) / 2
    w = lambda x, y: H[2, 0] * x + H[2, 1] * y + H[2, 2]  # noqa: E731
    wc = float(w(cx, cy))
    if wc == 0.0 or not np.isfinite(wc):
        return HomographyStats(inliers, len(src), float("nan"), float("nan"), float("inf"), float("inf"))
    det = float(np.linalg.det(H))
    min_w, outside, distortion = float("inf"), 0.0, 0.0
    with np.errstate(divide="ignore", invalid="ignore", over="ignore"):
        for x, y in ((cx, cy), (x0, y0), (x1, y0), (x0, y1), (x1, y1)):
            q = H @ np.array([x, y, 1.0])
            ratio = float(q[2]) / wc
            min_w = min(min_w, ratio)
            if ratio <= 0 or not np.all(np.isfinite(q)):
                outside = distortion = float("inf")
                continue
            mapped = q[:2] / q[2]
            jacobian_numerator = H[:2, :2] - np.outer(mapped, H[2, :2])
            local = float(np.sum(jacobian_numerator ** 2) / abs(det / q[2]))
            distortion = max(distortion, local) if np.isfinite(local) else float("inf")
            mx, my = mapped
            outside = max(outside, float(np.hypot(max(0.0, -mx, mx - width), max(0.0, -my, my - height))))
    return HomographyStats(inliers, len(src), det / wc ** 3, min_w, outside, distortion)


def residual_sane(r: float | None, width: int, height: int, params: Params) -> bool:
    return r is not None and 0 <= r <= params.max_residual_diag_frac * float(np.hypot(width, height))


def homography_sane(r: float | None, stats: HomographyStats | None, width: int, height: int, params: Params) -> bool:
    """android-app FusionEngine.homographySane: a fit that fails this is no evidence (diverged RANSAC, flip, blow-up)."""
    if stats is None or not residual_sane(r, width, height, params):
        return False
    diag = float(np.hypot(width, height))
    if not np.isfinite(stats.max_local_distortion) or stats.max_local_distortion > params.max_homography_local_distortion:
        return False
    if stats.inliers < params.min_homography_inliers or stats.inlier_frac < params.min_homography_inlier_frac:
        return False
    a = stats.area_scale
    if not np.isfinite(a) or a < 1 / params.max_homography_area_scale or a > params.max_homography_area_scale:
        return False
    if not np.isfinite(stats.min_corner_w) or stats.min_corner_w <= 0:
        return False
    return bool(np.isfinite(stats.corner_outside_px) and stats.corner_outside_px <= params.max_corner_outside_diag_frac * diag)


def fit_with_stats(raw: np.ndarray, src: np.ndarray, dst: np.ndarray, region: tuple[float, float, float, float],
                   width: int, height: int, params: Params,
                   source_transform: np.ndarray) -> tuple[float | None, HomographyStats | None, str | None]:
    """Keep a sane primary fit, or validate an image-plane forward/reverse fit using the same evidence gates."""
    if len(src) < 4:
        return None, None, None
    if not np.all(np.isfinite(src)):
        return float("nan"), None, "invalid_rotation"

    def measure(H: np.ndarray, method: str) -> tuple[float, HomographyStats, str]:
        with np.errstate(divide="ignore", invalid="ignore", over="ignore"):
            residual = symmetric_transfer(H, src, dst)
            stats = homography_stats(H, src, dst, params.ransac_thresh_px, region, width, height, source_transform)
        return residual, stats, method

    primary = fit_homography(src, dst, params)
    original = (None, None, None) if primary is None else measure(primary, "derotated_forward")
    if homography_sane(original[0], original[1], width, height, params):
        return original
    min_support = original[1].inliers if original[1] is not None else 0
    try:
        inverse_rotation = np.linalg.inv(source_transform)
    except np.linalg.LinAlgError:
        return float("nan"), None, "invalid_rotation"
    for reverse in (False, True):
        H = fit_homography(dst, raw, params) if reverse else fit_homography(raw, dst, params)
        if H is None:
            continue
        if reverse:
            try:
                H = np.linalg.inv(H)
            except np.linalg.LinAlgError:
                continue
        candidate = measure(H @ inverse_rotation, "image_reverse" if reverse else "image_forward")
        if candidate[1].inliers >= min_support and homography_sane(candidate[0], candidate[1], width, height, params):
            return candidate
        if original[2] is None:
            original = candidate
    return original


def analyze_geometry(clip: Clip, roi: ROI, params: Params, R_0N: np.ndarray | None) -> Geometry:
    """Full geometry stage. ``R_0N`` comes from the gyro, or None to use the flagged RANSAC fallback."""
    w, h = clip.size
    K = intrinsics(w, h, params.hfov_deg)
    p0, pN = track_keypoints(clip.gray, detect_keypoints(clip.gray[0], roi, params), params)
    box = roi_box(roi, w, h)
    in_roi = _in_box(p0, box)

    source: RotationSource = "gyro"
    if R_0N is None:
        source = "ransac_fallback"
        R_0N = estimate_rotation_ransac(p0, pN, K, params) if len(p0) >= 2 else np.eye(3)
    h_rot = K @ R_0N @ np.linalg.inv(K)
    with np.errstate(divide="ignore", invalid="ignore"):
        p0_derot = project(h_rot, p0, camera_rays=True)
    f_trans = pN - p0_derot  # f_obs - f_rot
    trans = np.linalg.norm(f_trans, axis=1)

    roi_p0, roi_trans = p0[in_roi], trans[in_roi]
    n_roi = len(roi_p0)
    cx, cy = (box[0] + box[2]) / 2, (box[1] + box[3]) / 2
    quadrants = np.bincount((roi_p0[:, 0] >= cx).astype(int) + 2 * (roi_p0[:, 1] >= cy).astype(int), minlength=4)
    trans_px = float(np.median(roi_trans)) if n_roi else 0.0
    trans_frac = trans_px / w
    r_roi, roi_stats, roi_fit_method = fit_with_stats(p0[in_roi], p0_derot[in_roi], pN[in_roi], box, w, h, params, h_rot)
    border = ~in_roi
    r_border, border_stats, _ = (fit_with_stats(p0[border], p0_derot[border], pN[border],
                                              (0.0, 0.0, float(w), float(h)), w, h, params, h_rot)
                                 if border.sum() >= params.min_border_keypoints else (None, None, None))

    if n_roi < params.min_roi_keypoints:
        reason = "too_few_keypoints"
    elif quadrants.min() < params.min_quadrant_keypoints:
        reason = "poor_coverage"
    elif r_roi is None:
        reason = "homography_failed"
    elif not homography_sane(r_roi, roi_stats, w, h, params):
        reason = "degenerate_homography"
    elif not np.isfinite(trans_frac) or trans_frac < params.min_trans_frac:
        reason = "insufficient_translation"
    elif clip.gate_violation_fraction is not None and clip.gate_violation_fraction > params.max_gate_violation_fraction:
        reason = "too_many_gate_violations"
    else:
        reason = "ok"
    return Geometry(source, roi_p0, roi_trans, n_roi, int(quadrants.min()), trans_px, trans_frac,
                    r_roi, r_border, reason == "ok", reason, roi_stats, border_stats, roi_fit_method)
