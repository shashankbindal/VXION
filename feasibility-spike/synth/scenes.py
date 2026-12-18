"""SYNTHETIC layered-depth scenes rendered under a known camera sweep.

  planar        one textured plane (what a screen/print replay looks like to geometry)
  layered       textured background + objects at several depths (a real 3-D item)
  screen_on_desk  flat screen in the ROI surrounded by a 3-D desk (replay with real background)
"""
from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path
from typing import Literal

import cv2
import numpy as np

from vixion_spike.config import Params
from vixion_spike.flow import intrinsics

SceneKind = Literal["planar", "layered", "screen_on_desk"]
SIZE = (Params().analysis_width, Params().analysis_height)  # (width, height): the app's portrait analysis frame
HFOV_DEG = 65.0
MARGIN = 160       # texture padding so parallax shifts never reveal an empty edge
FOCAL_Z = 0.5      # metres: depth of the "item" plane


@dataclass(frozen=True, slots=True)
class Layer:
    texture: np.ndarray   # BGR, padded size
    mask: np.ndarray      # uint8 {0,255}, padded size
    z: float              # metres


def _texture(rng: np.random.Generator, shape: tuple[int, int]) -> np.ndarray:
    base = rng.integers(0, 256, (*shape, 3), dtype=np.uint8)
    fine = cv2.GaussianBlur(base, (0, 0), 1.2)
    coarse = cv2.GaussianBlur(base, (0, 0), 6)
    img = cv2.addWeighted(fine, 0.6, coarse, 0.4, 0)
    return cv2.normalize(img, None, 0, 255, cv2.NORM_MINMAX)


def _blob_mask(rng: np.random.Generator, shape: tuple[int, int], box: tuple[int, int, int, int]) -> np.ndarray:
    mask = np.zeros(shape, np.uint8)
    x0, y0, x1, y1 = box
    cx, cy = int(rng.integers(x0, x1)), int(rng.integers(y0, y1))
    axes = (int(rng.integers(40, 90)), int(rng.integers(40, 90)))
    cv2.ellipse(mask, (cx, cy), axes, float(rng.integers(0, 180)), 0, 360, 255, -1)
    return mask


def make_scene(kind: SceneKind, seed: int) -> list[Layer]:
    rng = np.random.default_rng(seed)
    w, h = SIZE
    shape = (h + 2 * MARGIN, w + 2 * MARGIN)
    full = np.full(shape, 255, np.uint8)
    roi_box = (MARGIN + w // 4 + 40, MARGIN + h // 4 + 40, MARGIN + 3 * w // 4 - 40, MARGIN + 3 * h // 4 - 40)
    if kind == "planar":
        return [Layer(_texture(rng, shape), full, FOCAL_Z)]
    layers = [Layer(_texture(rng, shape), full, 1.2)]
    if kind == "layered":
        z_values = [0.9, 0.6, 0.4, 0.3]
        layers += [Layer(_texture(rng, shape), _blob_mask(rng, shape, roi_box), z) for z in z_values]
    else:  # screen_on_desk: 3-D desk clutter outside the ROI, one flat screen over the ROI
        outside = (MARGIN, MARGIN, MARGIN + w, MARGIN + h)
        layers += [Layer(_texture(rng, shape), _blob_mask(rng, shape, outside), z) for z in (0.9, 0.7, 0.5)]
        screen = np.zeros(shape, np.uint8)
        screen[MARGIN + h // 5: MARGIN + 4 * h // 5, MARGIN + w // 5: MARGIN + 4 * w // 5] = 255
        layers.append(Layer(_texture(rng, shape), screen, FOCAL_Z))
    return layers


def _shift(img: np.ndarray, dx: float, border: int) -> np.ndarray:
    h, w = img.shape[:2]
    m = np.float32([[1, 0, dx], [0, 1, 0]])
    return cv2.warpAffine(img, m, (w, h), flags=cv2.INTER_LINEAR, borderMode=border)


def render_frame(layers: list[Layer], tx: float, yaw: float) -> np.ndarray:
    """Camera translated by ``tx`` metres along +x and yawed by ``yaw`` rad (relative to frame 0)."""
    w, h = SIZE
    f = intrinsics(w, h, HFOV_DEG)[0, 0]
    canvas = None
    for layer in layers:
        dx = -f * tx / layer.z
        tex = _shift(layer.texture, dx, cv2.BORDER_REFLECT)
        if canvas is None:
            canvas = tex
        else:
            m = _shift(layer.mask, dx, cv2.BORDER_CONSTANT) > 127
            canvas[m] = tex[m]
    frame = canvas[MARGIN:MARGIN + h, MARGIN:MARGIN + w]
    if yaw:
        K = intrinsics(w, h, HFOV_DEG)
        R_0N = cv2.Rodrigues(np.array([0.0, -yaw, 0.0]))[0]
        frame = cv2.warpPerspective(frame, K @ R_0N @ np.linalg.inv(K), SIZE, borderMode=cv2.BORDER_REFLECT)
    return frame


def oracle_inverse_depth(layers: list[Layer]) -> np.ndarray:
    """Ground-truth inverse depth (1/z) of the keyframe, cropped to the frame."""
    w, h = SIZE
    inv = np.full(layers[0].mask.shape, 1.0 / layers[0].z, np.float32)
    for layer in layers[1:]:
        inv[layer.mask > 127] = 1.0 / layer.z
    return inv[MARGIN:MARGIN + h, MARGIN:MARGIN + w]


def write_clip(layers: list[Layer], video: Path, gyro: Path | None, sweep_m: float = 0.10,
               yaw_total: float = 0.0, n_frames: int = 150, fps: int = 30, hold_end_frames: int = 0) -> None:
    """Write an mp4 sweep plus a matching gyro CSV (Android device frame, 200 Hz) for the yaw component.

    An optional stationary tail gives slow motion uninterrupted time to reach the minimum capture duration."""
    writer = cv2.VideoWriter(str(video), cv2.VideoWriter_fourcc(*"mp4v"), fps, SIZE)
    for i in range(n_frames):
        u = i / (n_frames - 1)
        writer.write(render_frame(layers, sweep_m * u, yaw_total * u))
    if hold_end_frames:
        final_frame = render_frame(layers, sweep_m, yaw_total)
        for _ in range(hold_end_frames):
            writer.write(final_frame)
    writer.release()
    if gyro is not None:
        duration = (n_frames - 1) / fps
        t = np.arange(0.0, duration + hold_end_frames / fps + 1 / 200, 1 / 200)
        wy_camera = np.where(t <= duration, yaw_total / duration, 0.0)
        # camera-frame (0, wy, 0) -> Android frame diag(1,-1,-1): wy flips sign
        rows = np.stack([t, np.zeros_like(t), -wy_camera, np.zeros_like(t)], axis=1)
        np.savetxt(gyro, rows, delimiter=",", header="timestamp,wx,wy,wz", comments="")
