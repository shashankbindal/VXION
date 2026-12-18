# Android port notes: constants and algorithms to mirror

Reference code: `vixion_spike/` (Python). All values are defaults in `vixion_spike/config.py` / `scoring.py`; items marked **TUNE** must be replaced with values calibrated on real Phase 0 clips (never ship the placeholders as measured).

## One analysis geometry (why calibration transfers)
Every pixel quantity (`r_H`, the 2 px RANSAC threshold, `r_sat`, `trans_px`, the 0.02 x width gate, ROI content, FOV) is defined in **one frame: 480x640 upright portrait, 4:3 = the full sensor** (`AnalysisFrame` in Kotlin, `Params.analysis_width/height` here).
- App: ImageAnalysis requests 640x480 with a 4:3 aspect strategy; any other 4:3 size is `INTER_AREA`-resampled to 480x640; a non-4:3 stream aborts the sweep (`UNSUPPORTED_FRAME_ASPECT`) rather than measuring a cropped field of view.
- Recorder: CameraX `Recorder.setAspectRatio(RATIO_4_3)`, FHD quality (1440x1080 where supported). Camera2 crops only outputs whose aspect differs from the (4:3) active array, so a 4:3 video and the 4:3 analysis stream see the same sensor area; the recorder warns on screen if the camera hands back a non-4:3 video.
- Spike: `video.read_clip` `INTER_AREA`-resamples every frame to exactly 480x640 and **refuses** any other aspect (16:9 clips from the old recorder cannot be converted: they lack the sensor's top/bottom). `--camera-info` refuses a non-4:3 `video_size_px`.
- Chosen over normalising residuals by frame width: with identical frames the thresholds, the signed `roi_homography_residual` (px) and the backend contract stay unchanged, and non-scale effects (LK window, corner spacing, ROI content, FOV) also match, which a width normalisation would not fix.
- Pinned by `contracts/analysis_geometry.json` (written from the Kotlin constants by `GeometryContractTest`, asserted against `Params` by `tests/test_geometry_contract.py`).

## Pipeline order
1. Sweep window (`vixion_spike/sweep.py`, mirrors `SweepRecorder`): keyframe = first frame at least **0.5 s** after the first frame (camera warm-up) with gyro angular speed over the previous frame interval <= **0.35 rad/s** and ROI Laplacian (CV_16S) variance >= **60**; keep tracking from it; motion start = first later frame whose mean ROI keypoint displacement from the keyframe is >= **0.02 x frame width** (9.6 px; `SweepTracker.meanRoiDisplacementPx`), and it must come before a frame more than **5 s** after the keyframe; then track until the first frame **>= 3.0 s** after the motion start (app `CaptureConfig` allows 1.5-4 s). The analysed window is keyframe .. that frame. Clips without such a window get `gate_reason` `no_steady_keyframe` / `no_lateral_motion` / `sweep_incomplete`. Frames are the 480x640 analysis frames above; grayscale for flow; keyframe in colour.
2. Shi-Tomasi `goodFeaturesToTrack` on keyframe: ROI mask and complement mask separately, **maxCorners 300 each, qualityLevel 0.01, minDistance 7**, blockSize default.
3. Pyramidal LK frame-to-frame: **winSize 21x21, maxLevel 3**; backward track and drop points with **forward-backward error >= 1.0 px** or leaving the frame. A track survives only if valid in every frame. Final pair (p0 in frame 0, pN in last frame).
4. Rotation: `H_rot = K R_0N K^-1`. `K`: f = (W/2)/tan(hfov/2), principal point at image centre. App: `CameraIntrinsics.fromPhysical` (f_px = focal_mm / sensor_long_mm x 640). Spike: `hfov_portrait_deg` from `camera_info.json`, computed by the recorder with that same formula (51.3 deg on the moto g86 power), else the 65 deg placeholder (synthetic data only). `LENS_INTRINSIC_CALIBRATION` is recorded but not used yet (**TUNE**).
5. `a_i = pi(H_rot p0_i)`; `f_trans_i = pN_i - a_i` (equals f_obs - f_rot); `d_phys_i = ||f_trans_i||`.
6. ROI = normalised box (0.25, 0.25, 0.5, 0.5) = pixels (120, 160)-(360, 480). Keypoints inside the ROI (by p0) form the ROI set; the rest the border set.
7. `r_H^ROI`: `findHomography(a_roi -> pN_roi, RANSAC, 2.0 px)`, then mean over **all** ROI points of `0.5*(||pi(H a) - pN|| + ||pi(H^-1 pN) - a||)` (symmetric transfer, px). `r_H^border` identical on the border set when it has >= 15 points, else null.
8. Quality gates (any failure -> INSUFFICIENT_EVIDENCE, skip depth): ROI keypoints M >= **30**; each ROI quadrant (split at ROI centre) >= **5** keypoints; median `||f_trans||` over ROI >= **0.02 x frame width** (**TUNE**); homography found.
9. Depth (only if gates pass): Depth Anything V2 Small ONNX on keyframe 0.
   - Source `onnx-community/depth-anything-v2-small`, file `onnx/model.onnx` (fp32, ~99 MB), Apache-2.0. Input `pixel_values` 1x3xHxW float32 (dynamic H, W). Both sides: aspect kept, short side **252** (`Params.depth_short_side`, `--depth-short-side`; `DepthPreprocessor.SHORT_SIDE`), each side snapped to a multiple of 14 with round-half-up -> **252x336** for the analysis frame; OpenCV **INTER_AREA** resize; RGB, `/255`, ImageNet mean (0.485, 0.456, 0.406) / std (0.229, 0.224, 0.225), NCHW. Output relative inverse depth (larger = nearer), same size as the input.
   - ONNX Runtime on Android: plain CPU EP, 4 intra-op threads. The XNNPACK EP fails session creation on this model (5 `Resize` ops with `mode=linear`, `coordinate_transformation_mode=align_corners`; seen on a moto g86 power as `xnn_create_resize_bilinear2d_nhwc_fp32 failed. Status:2`). `BackendFallback` tries the configured backends in order and the signed `inference_backend` names the one that ran.
   - Normalise the map: `lo, hi = p2, p98` of the whole map; `scale = max(hi - lo, 0.25 * |median|, 1e-6)`; `d = (map - lo)/scale`.
   - Sample bilinearly at ROI keypoints p0 (pixel-centre convention, map scaled to frame size) -> `d_ai`.
   - `depth_variance = Var(d_ai)`; flat-scene abstain if `< eps_flat = 0.01` (**TUNE**).
   - `rho_s` = Spearman rank correlation(`d_ai`, `d_phys`) with average ranks for ties; if either vector is constant or has fewer than 2 values it is undefined (`None` / `null`) and the depth configuration abstains (`DEGENERATE_CORRELATION`).
10. Fusion (constants **TUNE** on the calibration split only; the evaluator writes them to `results/ablation.json`):
    - `S = w1 * clip(rho_s, 0, 1) + (1 - w1) * clip(r_H^ROI / r_sat, 0, 1)`; geometry-only is `w1 = 0`.
    - `S >= tau_high` -> CAPTURE_CHECKS_PASSED; `S <= tau_low` -> RECAPTURE_SUSPECTED; otherwise INSUFFICIENT_EVIDENCE. Abstain (INSUFFICIENT_EVIDENCE) first on gate failure or flat-depth.
    - Search grid used: `w1` in 0.1..0.9, `r_sat` in {2, 4, 8, 16, 32, 64} px; objective = max legit pass rate on calibration with FAR <= target, tie-break AUC then threshold gap.

## Gyro conventions (verify on device)
- Samples in the Android device frame; for upright portrait video convert to the OpenCV camera frame with `diag(1, -1, -1)`.
- `R_0N` = inverse of the camera's accumulated orientation: integrate body-frame increments `exp([w_mid * dt]x)` right-multiplied from the first to the last frame timestamp (trapezoid mid-rate, rates linearly interpolated at the endpoints), then transpose. Python: `vixion_spike/gyro.py`. Outside the sampled range the nearest sample's rate is **held** on both sides (np.interp clamping; `GyroMath.integrate`), so a frame a few ms past the newest gyro reading still rotates.
- Gyro clock must share the origin of the frame timestamps (`SensorEvent.timestamp` and CameraX frame timestamps are both `elapsedRealtimeNanos` based on most devices; confirm). Video orientation, device rotation and EIS must be fixed/off. Confirm the sign convention with the rotation-only sanity clip: it must come out `insufficient_translation` with `trans_frac` near 0. If it does not, flip the sign/axis map.

## Fallback without gyro (flagged, degraded)
Global rotation by RANSAC on bearing vectors: 200 iterations, 2-point Kabsch (SVD with det correction), inlier if reprojection error < 2.0 px, refit on the best inlier set, seeded RNG. Rows carry `rotation_source = "ransac_fallback"`. On a planar or distant scene this absorbs translation too, so the translation gate fires more often; keep it as a degraded mode, never as the headline configuration.

## Telemetry fields to emit (spec 5.3 `signals`)
`spearman_rho` = `rho_s`, `roi_homography_residual` = `r_H^ROI`, `depth_variance`, `roi_keypoints`, `inference_backend`, `latency_ms`. Add `rotation_source` and `gate_reason` to the signed telemetry so tampering with them breaks the signature.

## Timing split (for the latency column)
Geometry-only latency = tracking + gates + homography (`geometry_ms`, excludes video decode). Geometry+Depth = `geometry_ms + depth_ms`, where `depth_ms` is preprocess + ONNX run + sampling + correlation (null when the gate skipped depth). On Android, pre-warm the ORT session on app launch so first-capture latency excludes session creation.

## Cross-language checks
- `contracts/analysis_geometry.json`: every shared constant (frame size, sweep window, tracking, gates, depth input, policies).
- `contracts/geometry_vectors.json` (SYNTHETIC; `python -m synth.geometry_vectors`): a tracked sweep whose OpenCV outputs (tracks, RANSAC homographies) are inputs; `GeometryVectorsTest` must reproduce K, the gyro rotation (window overhanging the samples), derotation, parallax, `r_H` ROI/border, ROI quadrants, depth normalisation and sampling, `rho_s`, the fused score and the verdict, and the degenerate-Spearman case.
- Not covered on the JVM: OpenCV corner detection, LK and `findHomography` inside the app (same library, version 5.1.0 on Android vs the pip wheel here), the camera ISP scaler versus `INTER_AREA` on decoded H.264, and frame rate (the recorder writes 30 fps; the analysis stream targets 60 fps).
- Known remaining differences: the live gate-violation fraction (> 0.4 abstains) is applied by `scoring.py` only through the recorded `gate_pass`; the spike's RANSAC rotation fallback has no app equivalent (the app requires a gyro).

## Verdict refinements after calibration v1 (mirrored in `scoring.py` and `FusionEngine`)
Decision order: quality gates -> background leakage -> (fused depth only: flat scene, degenerate correlation) -> score band -> two downgrades that can only lower a verdict.
- **Background leakage** (`BACKGROUND_LEAKAGE`): a sane border fit with residual >= 4 px while the ROI residual is <= 1 px is RECAPTURE_SUSPECTED, in every configuration (it used to need the depth path). With the calibrated geometry-only band the ROI <= 1 px case is already below `tau_low`, so this changes the stated reason, not the verdict; it matters for the depth presets.
- **Low-relief gate** (`RELIEF_EVIDENCE`, geometry-only score): a suspicion needs `trans_px * min_relief_ratio >= tau_low * r_sat` (40.3 px). `min_relief_ratio` is the smallest `r_H^ROI / trans_px` of the scored real calibration clips, derived by `calibration.min_relief_ratio`. A shorter sweep gives `INSUFFICIENT_EVIDENCE` (`LOW_RELIEF_EVIDENCE`). It never touches a pass. On the held-out split it turns replay_10 (25.9 px of translation) from RECAPTURE into INSUFFICIENT; real_09 (ratio 0.0435) is already below the 4-clip calibration minimum.
- **Depth veto** (`DEPTH_VETO`, `rho_veto`): with w1 = 0 and depth on, a geometry pass becomes INSUFFICIENT when rho is defined, the depth map is not flat (>= `eps_flat`) and rho < `rho_veto`. A flat or undefined depth map never vetoes and depth never creates a pass. `rho_veto` is the lower third of the calibration gap between replay and real rho (`calibration.calibrate_rho_veto`). The app runs the model only after geometry passed.

