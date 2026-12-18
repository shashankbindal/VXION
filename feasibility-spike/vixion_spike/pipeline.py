"""One clip in, one JSON-serialisable row out."""
from __future__ import annotations

import csv
import json
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from .config import DEFAULT_ROI, ROI, Params
from .depth import DepthFn, depth_signals
from .flow import analyze_geometry, homography_sane
from .gyro import load_gyro, rotation_between
from .sweep import select_sweep
from .video import ASPECT_TOLERANCE, read_clip

LABELS = ("real", "replay")


@dataclass(frozen=True, slots=True)
class ClipSpec:
    clip_id: str
    video: Path
    gyro: Path | None = None
    label: str | None = None
    device: str | None = None
    scene: str | None = None
    split: str | None = None
    synthetic: bool = False


def read_manifest(path: Path) -> list[ClipSpec]:
    """Manifest columns: clip_id,video,gyro,label,device,scene,split[,synthetic]. Paths are relative to the CSV.

    The recorder's sanity_manifest.csv (clip_id,video,gyro,kind,device) is accepted too: its clips carry no label
    or split, so they can be extracted to check the gyro sign convention but never enter the evaluator's metrics.
    """
    specs = []
    with path.open(newline="", encoding="utf-8") as fh:
        reader = csv.DictReader(fh)
        if "kind" in (reader.fieldnames or ()):
            return [ClipSpec(r["clip_id"], path.parent / r["video"], path.parent / r["gyro"] if r.get("gyro") else None,
                             device=r["device"], scene=f"sanity_{r['kind']}") for r in reader]
        for r in reader:
            if r["label"] not in LABELS:
                raise ValueError(f"{r['clip_id']}: label must be one of {LABELS}, got {r['label']!r}")
            specs.append(ClipSpec(
                r["clip_id"], path.parent / r["video"], path.parent / r["gyro"] if r.get("gyro") else None,
                r["label"], r["device"], r["scene"], r["split"], r.get("synthetic", "0").strip() in ("1", "true", "True"),
            ))
    return specs


def hfov_from_camera_info(path: Path) -> float:
    """Portrait horizontal FOV (deg) of the analysis frame from the Android recorder's camera_info.json.

    The recorder writes it with the same optics model as the app's CameraIntrinsics.fromPhysical. It only describes the
    app's analysis frame when the video is 4:3 (full sensor, like the ImageAnalysis stream); 16:9 clips are refused.
    """
    camera = json.loads(path.read_text(encoding="utf-8"))["camera"]
    long_px, short_px = sorted(camera.get("video_size_px") or (0, 0), reverse=True)
    if short_px <= 0 or abs(short_px / long_px - 0.75) > ASPECT_TOLERANCE:
        raise ValueError(f"{path}: camera.video_size_px {camera.get('video_size_px')} is not 4:3; the app analyses the "
                         "full 4:3 sensor, so re-record with the current VIXION recorder")
    hfov = camera.get("hfov_portrait_deg")
    if not isinstance(hfov, (int, float)) or not 1.0 < hfov < 179.0:
        raise ValueError(f"{path}: camera.hfov_portrait_deg is missing or invalid ({hfov!r})")
    return float(hfov)


def process_clip(spec: ClipSpec, depth_fn: DepthFn | None, roi: ROI = DEFAULT_ROI, params: Params = Params(),
                 gyro_frame: str = "android", depth_backend: str = "none") -> dict[str, Any]:
    clip = read_clip(spec.video, params)
    gyro = load_gyro(spec.gyro, gyro_frame) if spec.gyro is not None else None
    row: dict[str, Any] = {
        "clip_id": spec.clip_id, "label": spec.label, "device": spec.device, "scene": spec.scene,
        "split": spec.split, "synthetic": spec.synthetic, "n_frames": len(clip.gray),
        "rotation_source": "gyro" if gyro is not None else "ransac_fallback", "n_roi_keypoints": 0, "quadrant_min": 0,
        "trans_px": None, "trans_frac": None, "r_h_roi": None, "r_h_border": None, "rho_s": None,
        "depth_variance": None, "gate_pass": False, "gate_reason": None, "geometry_ms": None, "depth_ms": None,
        "h_roi_inliers": None, "h_roi_points": None, "h_roi_area_scale": None, "h_roi_min_corner_w": None,
        "h_roi_corner_outside_px": None, "h_roi_max_local_distortion": None, "h_roi_fit_method": None,
        "depth_backend": depth_backend if depth_fn else "none",
    }
    sweep = select_sweep(clip, roi, params, gyro)
    if isinstance(sweep, str):
        return row | {"gate_reason": sweep}

    R_0N = rotation_between(*gyro, float(sweep.times[0]), float(sweep.times[-1])) if gyro is not None else None
    t0 = time.perf_counter()
    geo = analyze_geometry(sweep, roi, params, R_0N)
    row |= {
        "n_frames": len(sweep.gray), "n_roi_keypoints": geo.n_roi, "quadrant_min": geo.quadrant_min,
        "trans_px": geo.trans_px, "trans_frac": geo.trans_frac, "r_h_roi": geo.r_roi, "r_h_border": geo.r_border,
        "h_roi_fit_method": geo.roi_fit_method,
        "gate_violation_fraction": sweep.gate_violation_fraction,
        "border_homography_sane": homography_sane(geo.r_border, geo.border_stats, *sweep.size, params),
        "gate_pass": geo.gate_pass, "gate_reason": geo.gate_reason, "geometry_ms": (time.perf_counter() - t0) * 1000,
    }
    if geo.roi_stats is not None:
        st = geo.roi_stats
        row |= {"h_roi_inliers": st.inliers, "h_roi_points": st.points, "h_roi_area_scale": st.area_scale,
                "h_roi_min_corner_w": st.min_corner_w, "h_roi_corner_outside_px": st.corner_outside_px,
                "h_roi_max_local_distortion": st.max_local_distortion}
    if depth_fn is not None and geo.gate_pass:
        t0 = time.perf_counter()
        row["rho_s"], row["depth_variance"] = depth_signals(depth_fn, sweep.keyframe_bgr, geo.p0_roi, geo.trans_mag)
        row["depth_ms"] = (time.perf_counter() - t0) * 1000
    return row
