"""Depth Anything V2 Small (ONNX) inference, keypoint sampling, Spearman correlation, flat-scene variance.

Preprocessing mirrors android-app DepthEstimator / DepthPreprocessor: aspect-kept input with the short side at
``Params.depth_short_side`` and both sides snapped to the 14 px ViT patch grid, INTER_AREA resampling, ImageNet norm.
"""
from __future__ import annotations

import math
from collections.abc import Callable
from pathlib import Path

import cv2
import numpy as np
from scipy.ndimage import map_coordinates
from scipy.stats import spearmanr

from .config import Params

PATCH = 14
IMAGENET_MEAN = np.array([0.485, 0.456, 0.406], np.float32)
IMAGENET_STD = np.array([0.229, 0.224, 0.225], np.float32)

# Maps a BGR keyframe to a relative inverse-depth map (larger = nearer) of any resolution.
DepthFn = Callable[[np.ndarray], np.ndarray]


def depth_input_size(width: int, height: int, short_side: int) -> tuple[int, int]:
    """(width, height) with the frame's aspect, short side ``short_side``, both multiples of 14 (Kotlin roundToInt)."""
    scale = short_side / min(width, height)
    return tuple(max(1, math.floor(side * scale / PATCH + 0.5)) * PATCH for side in (width, height))


class DepthAnythingV2:
    """ONNX Runtime wrapper. Input 1x3xHxW (ImageNet norm, H and W multiples of 14), output relative inverse depth."""

    def __init__(self, model_path: Path, short_side: int = Params().depth_short_side) -> None:
        import onnxruntime as ort

        self.short_side = short_side
        self.session = ort.InferenceSession(str(model_path), providers=["CPUExecutionProvider"])
        self.input_name = self.session.get_inputs()[0].name

    def __call__(self, bgr: np.ndarray) -> np.ndarray:
        size = depth_input_size(bgr.shape[1], bgr.shape[0], self.short_side)
        rgb = cv2.cvtColor(cv2.resize(bgr, size, interpolation=cv2.INTER_AREA), cv2.COLOR_BGR2RGB)
        x = ((rgb.astype(np.float32) / 255.0 - IMAGENET_MEAN) / IMAGENET_STD).transpose(2, 0, 1)[None]
        out = self.session.run(None, {self.input_name: x})[0]
        return np.squeeze(out).astype(np.float32)


MIN_RANGE_FRAC = 0.25  # a map whose 2-98 percentile range is below 25% of its median is treated as flat


def normalize_depth(depth: np.ndarray) -> np.ndarray:
    """Scale to ~[0,1] by the 2nd-98th percentile range; the range floor stops noise on a flat map being stretched."""
    lo, hi = np.percentile(depth, [2, 98])
    floor = MIN_RANGE_FRAC * abs(float(np.median(depth)))
    return (depth - lo) / max(float(hi - lo), floor, 1e-6)


def sample_depth(depth: np.ndarray, pts: np.ndarray, frame_wh: tuple[int, int]) -> np.ndarray:
    """Bilinearly sample ``depth`` at frame-pixel keypoints (N,2)."""
    dh, dw = depth.shape
    sx, sy = dw / frame_wh[0], dh / frame_wh[1]
    coords = np.stack([(pts[:, 1] + 0.5) * sy - 0.5, (pts[:, 0] + 0.5) * sx - 0.5])
    return map_coordinates(depth, coords, order=1, mode="nearest")


def spearman_rho(d_ai: np.ndarray, d_phys: np.ndarray) -> float | None:
    """Spearman rank correlation, or None when undefined (fewer than 2 pairs or a constant side): the verdict abstains,
    as android-app Spearman.rho returning null -> DEGENERATE_CORRELATION."""
    if len(d_ai) < 2 or np.ptp(d_ai) == 0 or np.ptp(d_phys) == 0:
        return None
    return float(spearmanr(d_ai, d_phys).statistic)


def depth_signals(depth_fn: DepthFn, keyframe_bgr: np.ndarray, pts: np.ndarray, phys: np.ndarray) -> tuple[float | None, float]:
    """Return (rho_s, depth_variance) for ROI keypoints ``pts`` with physical proxy ``phys``."""
    d_ai = sample_depth(normalize_depth(depth_fn(keyframe_bgr)), pts, (keyframe_bgr.shape[1], keyframe_bgr.shape[0]))
    return spearman_rho(d_ai, phys), float(np.var(d_ai))
