"""Optional, training-free 'screen artifact' signals computed on a NATIVE-resolution keyframe crop.

Moire, pixel-grid and sub-pixel colour fringes live at spatial frequencies near the sensor's Nyquist limit. The
480x640 analysis frame used by the geometry pipeline is an area-downscale (2.5x here) that removes exactly those
cues, so these features must be computed on the full-resolution frame. An Android port would therefore need to keep
the native-resolution (e.g. 1200x1600 or full-sensor) keyframe crop of the ROI, in addition to the analysis frame.

Features (all pure numpy/OpenCV, no learned parameters):
  moire_peak_ratio  strongest off-centre peak of the windowed 2D FFT of luminance blocks over the local spectral
                    median (band-limited to mid/high frequencies); periodic grids score high, natural texture low.
  glare_frac        fraction of ROI pixels that are saturated specular highlights.
  flatness_cv       coefficient of variation of block-mean brightness across the ROI (low = evenly lit, backlit).
  chroma_hf_ratio   high-frequency difference between the R and B channels relative to green HF energy
                    (sub-pixel structure / colour fringes).
Each is a scalar. They are weak, hand-designed cues: this module only measures them; whether they separate the
classes is decided by evaluate_ablation.py --with-artifact on held-out data.
"""
from __future__ import annotations

import time
from dataclasses import asdict, dataclass
from pathlib import Path

import cv2
import numpy as np

from .config import ROI, Params
from .flow import roi_box
from .gyro import load_gyro
from .sweep import select_sweep
from .video import read_clip

FEATURE_NAMES = ("moire_peak_ratio", "glare_frac", "flatness_cv", "chroma_hf_ratio")


@dataclass(frozen=True, slots=True)
class ArtifactParams:
    block: int = 128               # FFT block size (px, native resolution)
    band_lo: float = 0.10          # analysed band, cycles/pixel (radial); excludes the DC / low-frequency content
    band_hi: float = 0.50
    saturation_level: int = 250    # luminance level counted as a saturated highlight
    flat_grid: int = 8             # flatness measured on a flat_grid x flat_grid block grid
    hf_sigma: float = 1.5          # Gaussian sigma of the high-pass used for the chroma feature


@dataclass(frozen=True, slots=True)
class ArtifactFeatures:
    moire_peak_ratio: float
    glare_frac: float
    flatness_cv: float
    chroma_hf_ratio: float

    def as_dict(self) -> dict[str, float]:
        return asdict(self)


def crop_roi(frame: np.ndarray, roi: ROI) -> np.ndarray:
    h, w = frame.shape[:2]
    x0, y0, x1, y1 = (int(round(v)) for v in roi_box(roi, w, h))
    return frame[y0:y1, x0:x1]


def luminance(bgr: np.ndarray) -> np.ndarray:
    return cv2.cvtColor(bgr, cv2.COLOR_BGR2GRAY).astype(np.float32)


def _band_mask(n: int, lo: float, hi: float) -> np.ndarray:
    f = np.fft.fftshift(np.fft.fftfreq(n))
    r = np.hypot(f[None, :], f[:, None])
    return (r >= lo) & (r <= hi)


def block_peak_ratios(gray: np.ndarray, p: ArtifactParams = ArtifactParams()) -> np.ndarray:
    """Per-block ratio of the strongest spectral peak to the median spectral magnitude in the analysed band."""
    n = p.block
    win = np.outer(np.hanning(n), np.hanning(n)).astype(np.float32)
    mask = _band_mask(n, p.band_lo, p.band_hi)
    h, w = gray.shape
    ratios = []
    for y in range(0, h - n + 1, n):
        for x in range(0, w - n + 1, n):
            blk = gray[y:y + n, x:x + n]
            blk = (blk - blk.mean()) * win
            mag = np.abs(np.fft.fftshift(np.fft.fft2(blk)))[mask]
            med = float(np.median(mag))
            if med > 1e-6:
                ratios.append(float(mag.max()) / med)
    return np.asarray(ratios, np.float64)


def moire_peak_ratio(gray: np.ndarray, p: ArtifactParams = ArtifactParams()) -> float:
    """Median over blocks of the peak-to-median spectral ratio (a screen covers the whole ROI, so use the median)."""
    r = block_peak_ratios(gray, p)
    return float(np.median(r)) if len(r) else 0.0


def glare_frac(gray: np.ndarray, p: ArtifactParams = ArtifactParams()) -> float:
    return float((gray >= p.saturation_level).mean())


def flatness_cv(gray: np.ndarray, p: ArtifactParams = ArtifactParams()) -> float:
    g = p.flat_grid
    h, w = gray.shape
    small = cv2.resize(gray, (g, g), interpolation=cv2.INTER_AREA)  # block means
    m = float(small.mean())
    return float(small.std() / m) if m > 1e-6 else 0.0


def chroma_hf_ratio(bgr: np.ndarray, p: ArtifactParams = ArtifactParams()) -> float:
    f = bgr.astype(np.float32)
    hp = f - cv2.GaussianBlur(f, (0, 0), p.hf_sigma)
    b, g, r = hp[..., 0], hp[..., 1], hp[..., 2]
    denom = float(np.abs(g).mean())
    return float(np.abs(r - b).mean() / denom) if denom > 1e-6 else 0.0


def compute_features(native_bgr: np.ndarray, roi: ROI, p: ArtifactParams = ArtifactParams()) -> ArtifactFeatures:
    """Features of one native-resolution BGR keyframe, inside the ROI."""
    crop = crop_roi(native_bgr, roi)
    gray = luminance(crop)
    return ArtifactFeatures(moire_peak_ratio(gray, p), glare_frac(gray, p), flatness_cv(gray, p), chroma_hf_ratio(crop, p))


def mean_features(frames: list[np.ndarray], roi: ROI, p: ArtifactParams = ArtifactParams()) -> ArtifactFeatures:
    """Average over a few sharp keyframes to damp single-frame noise."""
    feats = [compute_features(f, roi, p).as_dict() for f in frames]
    return ArtifactFeatures(**{k: float(np.mean([f[k] for f in feats])) for k in FEATURE_NAMES})


def _roi_sharpness(bgr: np.ndarray, roi: ROI) -> float:
    return float(np.var(cv2.Laplacian(luminance(crop_roi(bgr, roi)), cv2.CV_32F)))


def sharpest_native_frames(video: Path, start: int, stop: int, roi: ROI, n: int = 3) -> tuple[list[np.ndarray], list[int]]:
    """The n sharpest (ROI Laplacian variance) native-resolution frames with index in [start, stop)."""
    cap = cv2.VideoCapture(str(video))
    if not cap.isOpened():
        raise FileNotFoundError(f"cannot open video: {video}")
    best: list[tuple[float, int, np.ndarray]] = []
    try:
        for i in range(stop):
            ok, frame = cap.read()
            if not ok:
                break
            if i < start:
                continue
            s = _roi_sharpness(frame, roi)
            if len(best) < n or s > best[-1][0]:
                best = sorted(best + [(s, i, frame)], key=lambda t: -t[0])[:n]
    finally:
        cap.release()
    if not best:
        raise ValueError(f"no frames in [{start}, {stop}) of {video}")
    return [b[2] for b in best], [b[1] for b in best]


def extract_clip_features(video: Path, gyro: Path | None, roi: ROI, params: Params = Params(),
                          n_frames: int = 3) -> tuple[ArtifactFeatures, dict[str, object]]:
    """Features on the sharpest native frames of the app's sweep window (falls back to the whole clip if no sweep)."""
    clip = read_clip(video, params)
    g = load_gyro(gyro) if gyro is not None else None
    sweep = select_sweep(clip, roi, params, g)
    if isinstance(sweep, str):
        start, stop, note = 0, len(clip.gray), f"no sweep ({sweep}); whole clip used"
    else:
        start = int(np.argmin(np.abs(clip.times - sweep.times[0])))
        stop = start + len(sweep.gray)
        note = "sweep window"
    frames, idx = sharpest_native_frames(video, start, stop, roi, n_frames)
    h, w = frames[0].shape[:2]
    t0 = time.perf_counter()
    feats = mean_features(frames, roi)
    return feats, {"frames": sorted(idx), "native_size": [w, h], "window": note,
                   "features_ms": (time.perf_counter() - t0) * 1000}


# --------------------------------------------------------------------------------------------------------------
# Calibration of a one-feature flag and its fusion with the geometry verdict. Pure functions; calibration split only.
# --------------------------------------------------------------------------------------------------------------
@dataclass(frozen=True, slots=True)
class FlagRule:
    """flag = (direction * value) > (direction * threshold); direction +1: screens score HIGH, -1: screens score LOW."""
    feature: str
    direction: int
    threshold: float
    separable_on_calibration: bool

    def flags(self, value: float | None) -> bool:
        return value is not None and self.direction * (value - self.threshold) > 0


def calibrate_flag(real: list[float], replay: list[float], feature: str, direction: int | None = None) -> FlagRule:
    """Threshold for one feature from calibration values only.

    direction None: chosen from the calibration data (replays higher on average -> +1, else -1).
    If every replay lies beyond every real clip the threshold is the midpoint of the gap; otherwise it sits at the most
    extreme real value (zero false flags on the calibration reals, the same stance as the geometry thresholds).
    """
    if not real or not replay:
        raise ValueError("calibration needs both real and replay values")
    d = direction if direction is not None else (1 if np.mean(replay) >= np.mean(real) else -1)
    r, p = np.asarray(real) * d, np.asarray(replay) * d
    separable = bool(p.min() > r.max())
    t = (p.min() + r.max()) / 2 if separable else float(r.max())
    return FlagRule(feature, d, float(t * d), separable)


def separable_rules(cal_rows: list[dict]) -> list[FlagRule]:
    """Rules for the features that perfectly separate the calibration split in either direction (the 'any-vote' set)."""
    rules = []
    for name in FEATURE_NAMES:
        real = [r[name] for r in cal_rows if r["label"] == "real" and r.get(name) is not None]
        replay = [r[name] for r in cal_rows if r["label"] == "replay" and r.get(name) is not None]
        rule = calibrate_flag(real, replay, name)
        if rule.separable_on_calibration:
            rules.append(rule)
    return rules


def artifact_flagged(row: dict, rules: list[FlagRule]) -> bool:
    return any(rule.flags(row.get(rule.feature)) for rule in rules)


def fuse_with_geometry(geometry_verdict: str, flagged: bool, recapture: str = "RECAPTURE_SUSPECTED") -> str:
    """Geometry PASS AND no artifact flag. A flag can only remove a pass or turn uncertainty into RECAPTURE; it can
    never create a pass, so it cannot raise the false-accept rate. Its cost is falsely flagged legitimate clips."""
    return recapture if flagged else geometry_verdict
