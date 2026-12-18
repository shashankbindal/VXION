"""Every tunable constant of the geometry pipeline, in one place.

The values that must equal the Android app's are pinned by ../contracts/analysis_geometry.json (written from the
Kotlin constants by android-app's GeometryContractTest, asserted against these defaults by tests/test_geometry_contract.py).
"""
from __future__ import annotations

from dataclasses import dataclass

ROI = tuple[float, float, float, float]  # normalised (x, y, w, h) of the claimed-item box


@dataclass(frozen=True, slots=True)
class Params:
    # --- analysis frame: the Android ImageAnalysis frame, upright portrait, full 4:3 sensor field of view ---
    analysis_width: int = 480         # every frame is area-resampled to exactly this size before analysis
    analysis_height: int = 640
    hfov_deg: float = 65.0            # horizontal FOV of the analysis frame; replaced by --camera-info for recorder clips
    # --- sweep window, as the app's SweepRecorder: first steady sharp frame (keyframe), tracked until the mean ROI
    #     displacement from it reaches motion_start_frac of the frame width (motion start), then opens the finish window ---
    sweep_duration_s: float = 3.0              # minimum slide time before a manual finish
    max_sweep_duration_s: float = 8.0          # automatic finish if the user has not stopped
    slide_target_frac: float = 0.125           # horizontal image movement used by the capture guide
    motion_start_frac: float = 0.02            # mean ROI keypoint displacement / frame width that starts the sweep clock
    motion_start_timeout_s: float = 5.0        # no motion start this long after the keyframe -> "no_lateral_motion"
    keyframe_timeout_s: float = 6.0             # wait this long for a sharp keyframe with usable tracks
    keyframe_warmup_s: float = 0.5            # no keyframe in the first 0.5 s (camera AE/AF/OIS settle on stream start)
    max_flow_roi_widths_per_s: float = 1.5     # live too-fast gate after the motion trigger
    keyframe_max_angular_speed: float = 0.35   # rad/s, the live tilt gate
    keyframe_min_laplacian_var: float = 60.0   # variance of the ROI Laplacian (CV_16S), the live blur gate
    # --- tracking ---
    max_corners: int = 300            # Shi-Tomasi corners per region (ROI / border)
    quality: float = 0.01
    min_distance: int = 7
    lk_window: int = 21
    lk_levels: int = 3
    fb_thresh_px: float = 1.0         # forward-backward LK consistency
    ransac_thresh_px: float = 2.0     # homography + rotation RANSAC inlier threshold
    ransac_iters: int = 200           # rotation-fallback RANSAC iterations (spike only: the app always has a gyro)
    min_border_keypoints: int = 15    # r_H^border is reported only with at least this many border tracks
    # --- quality gates ---
    min_roi_keypoints: int = 30       # M_min
    min_quadrant_keypoints: int = 5   # coverage gate per ROI quadrant
    min_trans_frac: float = 0.02      # median |f_trans| / frame width required (rejects rotation / static)
    max_gate_violation_fraction: float = 0.4 # fraction of slide intervals tilted or too fast
    leakage_border_min_px: float = 4.0       # planar-item rule requires a sane non-planar border fit
    leakage_roi_max_px: float = 1.0
    eps_flat: float = 0.01            # flat-scene variance gate on normalised depth (provisional)
    # --- homography sanity ("degenerate_homography" / app DEGENERATE_HOMOGRAPHY): physical plausibility bounds derived
    #     from the analysis frame, not tuned operating points (app FusionConfig) ---
    max_residual_diag_frac: float = 0.125        # r_H above 0.125 x frame diagonal (100 px) cannot come from a sane fit
    min_homography_inliers: int = 8              # RANSAC consensus: pairs with forward error <= ransac_thresh_px ...
    min_homography_inlier_frac: float = 0.05     # ... and at least this fraction of all pairs
    max_homography_local_distortion: float = 10.1  # Jacobian condition <= 10 at the centre and corners
    max_homography_area_scale: float = 4.0       # det(H)/w_c^3 at the region centre in [1/x, x]; <= 0 is a flip
    max_corner_outside_diag_frac: float = 0.25   # mapped region corners at most this x diagonal outside the frame
    # --- depth ---
    depth_short_side: int = 252       # Depth Anything V2 input short side; aspect kept, both sides snapped to 14 px
    seed: int = 0


DEFAULT_ROI: ROI = (0.25, 0.25, 0.5, 0.5)
