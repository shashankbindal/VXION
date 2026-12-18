"""Calibration-split-only tuning of fusion weights / thresholds, plus held-out metric computation."""
from __future__ import annotations

import itertools
from collections.abc import Sequence
from typing import Any, Mapping

import numpy as np

from .scoring import INSUFFICIENT, PASSED, RECAPTURE, Fusion, abstains, background_leakage, fused_score, quality_fails, verdict

Row = Mapping[str, Any]
W1_GRID = (0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.9)
R_SAT_GRID = (2.0, 4.0, 8.0, 16.0, 32.0, 64.0)
EPS = 1e-6


def _scores(rows: Sequence[Row], use_depth: bool, eps_flat: float, w1: float, r_sat: float) -> tuple[np.ndarray, np.ndarray]:
    """Fused scores of non-abstaining (real, replay) rows."""
    out = {}
    for label in ("real", "replay"):
        out[label] = np.array([fused_score(r.get("rho_s"), r["r_h_roi"], w1, r_sat) for r in rows
                               if r["label"] == label and not abstains(r, use_depth, eps_flat)
                               and not background_leakage(r)])
    return out["real"], out["replay"]


def _thresholds(real: np.ndarray, replay: np.ndarray, n_real: int, n_replay: int,
                far_target: float, frr_target: float, fixed_false_rejects: int = 0) -> tuple[float, float, float]:
    """Return (tau_low, tau_high, gap). Replays above tau_high number <= far_target * n_replay;
    reals below tau_low number <= frr_target * n_real. If separable the band sits in the middle third of the gap."""
    desc, asc = np.sort(replay)[::-1], np.sort(real)
    k_far = int(far_target * n_replay)
    k_frr = max(0, int(frr_target * n_real) - fixed_false_rejects)
    b_r = float(desc[k_far]) if k_far < len(desc) else 0.0  # highest replay score we refuse to pass
    b_l = float(asc[k_frr]) if k_frr < len(asc) else 1.0    # lowest real score we refuse to flag
    gap = b_l - b_r
    if gap > 0:
        return b_r + gap / 3, b_r + 2 * gap / 3, gap
    high = b_r + EPS
    return min(b_l - EPS, high - EPS), high, gap


def _auc(real: np.ndarray, replay: np.ndarray) -> float:
    diff = real[:, None] - replay[None, :]
    return float((diff > 0).mean() + 0.5 * (diff == 0).mean())


def min_relief_ratio(cal_rows: Sequence[Row], use_depth: bool, eps_flat: float) -> float:
    """Smallest ROI residual per px of lateral translation among scored real calibration clips: how little relief a
    real item has shown. Only the geometry-only score reads the residual alone, so the fused configuration gets 0."""
    if use_depth:
        return 0.0
    ratios = [r["r_h_roi"] / r["trans_px"] for r in cal_rows
              if r["label"] == "real" and not abstains(r, use_depth, eps_flat) and not background_leakage(r) and r.get("trans_px")]
    if not ratios:
        raise ValueError("calibration split has no scored real clip to bound the relief of real items")
    return float(min(ratios))


def calibrate_rho_veto(cal_rows: Sequence[Row], eps_flat: float) -> float:
    """Depth-veto threshold on calibration rows only: the lower third of the gap between the highest replay rho and the
    lowest real rho (conservative towards legitimate items, still above every calibration replay).
    Raises if the calibration clips do not separate on rho: then there is no basis for a veto."""
    informative = [r for r in cal_rows if not quality_fails(r) and r["depth_variance"] is not None
                   and r["depth_variance"] >= eps_flat and r["rho_s"] is not None]
    real = [r["rho_s"] for r in informative if r["label"] == "real"]
    replay = [r["rho_s"] for r in informative if r["label"] == "replay"]
    if not real or not replay or max(replay) >= min(real):
        raise ValueError("calibration clips do not separate on depth rho: no veto threshold can be justified")
    return max(replay) + (min(real) - max(replay)) / 3


def calibrate(cal_rows: Sequence[Row], use_depth: bool, eps_flat: float,
              far_target: float = 0.0, frr_target: float = 0.0) -> Fusion:
    """Grid-search (w1, r_sat) on calibration rows ONLY: maximise legit pass rate, then AUC, then gap."""
    n_real = sum(r["label"] == "real" for r in cal_rows)
    n_replay = sum(r["label"] == "replay" for r in cal_rows)
    if not n_real or not n_replay:
        raise ValueError("calibration split needs both real and replay clips")
    fixed_rejects = [r for r in cal_rows if not abstains(r, use_depth, eps_flat) and background_leakage(r)]
    fixed_false_rejects = sum(r["label"] == "real" for r in fixed_rejects)
    fixed_replays = any(r["label"] == "replay" for r in fixed_rejects)
    best_key, best = None, None
    for w1, r_sat in itertools.product(W1_GRID if use_depth else (0.0,), R_SAT_GRID):
        real, replay = _scores(cal_rows, use_depth, eps_flat, w1, r_sat)
        if not len(real) or (not len(replay) and not fixed_replays):
            continue
        low, high, gap = _thresholds(real, replay, n_real, n_replay, far_target, frr_target, fixed_false_rejects)
        key = (float((real >= high).sum()) / n_real, _auc(real, replay) if len(replay) else 0.5, gap)
        if best_key is None or key > best_key:
            best_key, best = key, Fusion(w1, r_sat, low, high, min_relief_ratio(cal_rows, use_depth, eps_flat))
    if best is None:
        raise ValueError("calibration split has no clips that pass the quality gates for both classes")
    return best


def evaluate(rows: Sequence[Row], fusion: Fusion, use_depth: bool, eps_flat: float) -> dict[str, Any]:
    """FAR, legit pass rate, uncertain rate and latency on held-out rows."""
    verdicts = [(r["label"], verdict(r, fusion, use_depth, eps_flat)) for r in rows]
    real = [v for lab, v in verdicts if lab == "real"]
    replay = [v for lab, v in verdicts if lab == "replay"]
    # Clips the app would never have tracked (no keyframe / incomplete sweep) have no latency to report.
    runs_depth = use_depth or fusion.rho_veto is not None
    latency = np.array([r["geometry_ms"] + ((r["depth_ms"] or 0.0) if runs_depth else 0.0)
                        for r in rows if r["geometry_ms"] is not None])
    return {
        "n_real": len(real), "n_replay": len(replay),
        "far": replay.count(PASSED) / len(replay),
        "legit_pass_rate": real.count(PASSED) / len(real),
        "legit_flagged_recapture": real.count(RECAPTURE) / len(real),
        "replay_caught_rate": replay.count(RECAPTURE) / len(replay),
        "uncertain_rate": sum(v == INSUFFICIENT for _, v in verdicts) / len(verdicts),
        "latency_median_ms": float(np.median(latency)) if len(latency) else None,
        "latency_p95_ms": float(np.percentile(latency, 95)) if len(latency) else None,
    }
