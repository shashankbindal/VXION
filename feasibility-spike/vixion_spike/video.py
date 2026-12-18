"""Video decoding into the app's analysis geometry: every frame area-resampled to exactly the Android analysis size."""
from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path

import cv2
import numpy as np

from .config import Params

ASPECT_TOLERANCE = 0.01  # relative; decoders may report a few padding rows


@dataclass(frozen=True, slots=True)
class Clip:
    bgr: list[np.ndarray]      # colour frames at the analysis size
    gray: list[np.ndarray]     # uint8 grayscale of the same frames
    times: np.ndarray          # seconds from the first decoded frame (the gyro CSV origin), float64, len == len(gray)
    gate_violation_fraction: float | None = None  # measured only when a guided window is selected

    @property
    def size(self) -> tuple[int, int]:
        """(width, height) of the analysis frames."""
        h, w = self.gray[0].shape
        return w, h

    @property
    def keyframe_bgr(self) -> np.ndarray:
        return self.bgr[0]

    def window(self, start: int, stop: int, *, gate_violation_fraction: float | None = None) -> Clip:
        """Frames [start, stop), keeping their absolute timestamps so gyro integration stays aligned."""
        return Clip(self.bgr[start:stop], self.gray[start:stop], self.times[start:stop], gate_violation_fraction)


def _frame_times(pts_ms: list[float], fps: float) -> np.ndarray:
    """Container timestamps (phone recordings are often variable frame rate), else the nominal fps grid."""
    pts = np.asarray(pts_ms, np.float64) / 1000.0
    if len(pts) > 1 and np.all(np.isfinite(pts)) and np.all(np.diff(pts) > 0):
        return pts - pts[0]
    return np.arange(len(pts_ms)) / fps


def to_analysis_frame(frame: np.ndarray, params: Params) -> np.ndarray:
    """Area-resample to exactly (analysis_width, analysis_height), as the app does with a non-native analysis size.

    Refuses any other aspect ratio: a 16:9 recording is a crop of the 4:3 sensor, so its field of view and ROI content
    differ from the app's full-sensor analysis frame and no resampling can recover them.
    """
    h, w = frame.shape[:2]
    target = (params.analysis_width, params.analysis_height)
    if abs((w / h) / (target[0] / target[1]) - 1.0) > ASPECT_TOLERANCE:
        raise ValueError(f"frames are {w}x{h}, but analysis needs {target[0]}:{target[1]} portrait (the app's full-sensor "
                         "4:3 frame); re-record with the current VIXION recorder")
    if (w, h) == target:
        return frame
    return cv2.resize(frame, target, interpolation=cv2.INTER_AREA)


def read_clip(path: Path, params: Params = Params()) -> Clip:
    cap = cv2.VideoCapture(str(path))
    if not cap.isOpened():
        raise FileNotFoundError(f"cannot open video: {path}")
    fps = cap.get(cv2.CAP_PROP_FPS) or 30.0
    bgr: list[np.ndarray] = []
    pts_ms: list[float] = []
    try:
        while True:
            ok, frame = cap.read()
            if not ok:
                break
            pts_ms.append(cap.get(cv2.CAP_PROP_POS_MSEC))
            bgr.append(to_analysis_frame(frame, params))
    except ValueError as e:
        raise ValueError(f"{path}: {e}") from None
    finally:
        cap.release()
    if len(bgr) < 2:
        raise ValueError(f"video has fewer than 2 usable frames: {path}")
    return Clip(bgr, [cv2.cvtColor(f, cv2.COLOR_BGR2GRAY) for f in bgr], _frame_times(pts_ms, fps))
