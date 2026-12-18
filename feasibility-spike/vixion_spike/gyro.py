"""Gyroscope CSV loading and rotation integration.

Conventions (mirror on Android):
  * CSV columns: timestamp (seconds), wx, wy, wz (rad/s).
  * Samples are expressed in the *Android device frame* (x right, y up, z out of screen) unless
    ``frame="camera"``. For an upright portrait recording this maps to the OpenCV camera frame
    (x right, y down, z forward) by diag(1, -1, -1).
  * ``rotation_between`` returns R_0N such that a bearing X_0 in frame 0 appears as X_N = R_0N X_0
    in frame N, so the rotational homography is H_rot = K R_0N K^-1.
  * Outside the sampled range the rate of the nearest sample is held (np.interp clamping); android-app GyroMath.integrate
    applies the same policy, so a frame a few ms past the last gyro sample rotates identically on both sides.
"""
from __future__ import annotations

from pathlib import Path

import numpy as np
from scipy.spatial.transform import Rotation

ANDROID_TO_CAMERA = np.diag([1.0, -1.0, -1.0])


def load_gyro(path: Path, frame: str = "android") -> tuple[np.ndarray, np.ndarray]:
    """Return (timestamps_s, omega_camera[N,3])."""
    data = np.genfromtxt(path, delimiter=",", names=True, dtype=np.float64)
    t = data["timestamp"]
    omega = np.stack([data["wx"], data["wy"], data["wz"]], axis=1)
    if frame == "android":
        omega = omega @ ANDROID_TO_CAMERA.T
    elif frame != "camera":
        raise ValueError(f"unknown gyro frame: {frame}")
    if np.any(np.diff(t) <= 0):
        raise ValueError("gyro timestamps must be strictly increasing")
    return t, omega


def rotation_between(t_gyro: np.ndarray, omega: np.ndarray, t0: float, t1: float) -> np.ndarray:
    """Integrate body-frame angular velocity over [t0, t1]; return R_0N (3x3). Identity for an empty interval."""
    if t1 <= t0:
        return np.eye(3)
    inside = (t_gyro > t0) & (t_gyro < t1)
    grid = np.concatenate([[t0], t_gyro[inside], [t1]])
    w = np.stack([np.interp(grid, t_gyro, omega[:, k]) for k in range(3)], axis=1)
    w_mid = 0.5 * (w[1:] + w[:-1])
    steps = w_mid * np.diff(grid)[:, None]
    camera_orientation = Rotation.identity()
    for step in steps:  # body-frame increments compose on the right
        camera_orientation = camera_orientation * Rotation.from_rotvec(step)
    return camera_orientation.as_matrix().T
