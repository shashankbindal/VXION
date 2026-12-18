"""Ablation: Geometry-only vs Geometry+Depth. Tunes on the calibration split only, reports the test split only.

python evaluate_ablation.py --rows rows.jsonl --out-dir results/
Rows come from extract_flow_depth.py --manifest (needs label/device/scene/split). SYNTHETIC rows are refused
unless --allow-synthetic, and then every output is stamped SYNTHETIC.
"""
from __future__ import annotations

import argparse
import json
from dataclasses import asdict
from pathlib import Path
from typing import Any

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402

from vixion_spike.calibration import calibrate, evaluate  # noqa: E402
from vixion_spike.config import Params  # noqa: E402

BANNER = "SYNTHETIC DATA - NOT REAL MEASUREMENTS"
COLORS = {"real": "#1b6ca8", "replay": "#d1495b"}


def load_rows(path: Path) -> list[dict[str, Any]]:
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines() if line.strip()]


def split_rows(rows: list[dict], allow_synthetic: bool) -> tuple[list[dict], list[dict], bool, list[str]]:
    flags = {bool(r["synthetic"]) for r in rows}
    if len(flags) > 1:
        raise SystemExit("refusing to mix SYNTHETIC and real rows")
    synthetic = flags == {True}
    if synthetic and not allow_synthetic:
        raise SystemExit("rows are SYNTHETIC; pass --allow-synthetic to run (outputs will be stamped)")
    bad = {r["split"] for r in rows} - {"calibration", "test"}
    if bad:
        raise SystemExit(f"split must be 'calibration' or 'test', got {sorted(bad)}")
    cal = [r for r in rows if r["split"] == "calibration"]
    test = [r for r in rows if r["split"] == "test"]
    if not cal or not test:
        raise SystemExit("need both calibration and test rows")
    shared_scenes = {r["scene"] for r in cal} & {r["scene"] for r in test}
    if shared_scenes:
        raise SystemExit(f"scenes leak across splits: {sorted(shared_scenes)}")
    warnings = []
    if shared_devices := {r["device"] for r in cal} & {r["device"] for r in test}:
        warnings.append(f"devices appear in both splits: {sorted(shared_devices)}")
    if any(r["rotation_source"] != "gyro" for r in rows):
        warnings.append("some rows used the RANSAC rotation fallback (no gyro): translation estimates are degraded")
    return cal, test, synthetic, warnings


def scatter(rows: list[dict], path: Path, synthetic: bool) -> None:
    fig, ax = plt.subplots(figsize=(6.5, 4.8))
    for label, color in COLORS.items():
        for split, marker in (("calibration", "o"), ("test", "^")):
            pts = [(r["r_h_roi"], r["rho_s"]) for r in rows
                   if r["label"] == label and r["split"] == split and r["rho_s"] is not None]
            if pts:
                ax.scatter(*zip(*pts), c=color, marker=marker, s=48, alpha=0.85, label=f"{label} ({split})")
    ax.set_xscale("symlog", linthresh=1.0)
    ax.set_xlabel(r"ROI homography residual $r_H^{ROI}$ (px, symlog)")
    ax.set_ylabel(r"Spearman $\rho_s$ (depth vs. physical flow)")
    ax.set_title(f"{BANNER}\n" if synthetic else "")
    ax.grid(alpha=0.3)
    ax.legend(fontsize=8)
    fig.tight_layout()
    fig.savefig(path, dpi=150)
    plt.close(fig)


def _ms(value: float | None) -> str:
    return "n/a" if value is None else f"{value:.0f}"


def markdown(results: dict[str, Any], fusions: dict[str, Any], synthetic: bool, warnings: list[str], counts: tuple[int, int]) -> str:
    lines = [f"# {BANNER}", ""] if synthetic else []
    lines += ["# Ablation (held-out test split)", "",
              f"Calibration clips: {counts[0]}, test clips: {counts[1]}. Thresholds tuned on calibration only.", "",
              "| Configuration | FAR (replays passed) | Legit pass rate | Uncertain rate | Median / p95 latency (ms) |",
              "| :--- | :--- | :--- | :--- | :--- |"]
    for name, m in results.items():
        lines.append(f"| {name} | {m['far']:.1%} ({m['n_replay']} replays) | {m['legit_pass_rate']:.1%} ({m['n_real']} real) | "
                     f"{m['uncertain_rate']:.1%} | {_ms(m['latency_median_ms'])} / {_ms(m['latency_p95_ms'])} |")
    lines += ["", "Tuned constants (calibration split):", ""]
    lines += [f"- {name}: `{f}`" for name, f in fusions.items()]
    lines += ["", *[f"> Warning: {w}" for w in warnings]]
    return "\n".join(lines) + "\n"


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--rows", type=Path, required=True)
    p.add_argument("--out-dir", type=Path, default=Path("results"))
    p.add_argument("--far-target", type=float, default=0.0, help="max FAR allowed on the calibration split")
    p.add_argument("--frr-target", type=float, default=0.0, help="max legit clips flagged RECAPTURE on calibration")
    p.add_argument("--eps-flat", type=float, default=Params().eps_flat)
    p.add_argument("--allow-synthetic", action="store_true")
    args = p.parse_args(argv)

    rows = load_rows(args.rows)
    cal, test, synthetic, warnings = split_rows(rows, args.allow_synthetic)
    if any(r["gate_pass"] and r["depth_variance"] is None for r in rows):
        raise SystemExit("rows lack depth signals; re-run extract_flow_depth.py with --model")

    configs = {"Geometry only (r_H^ROI)": False, "Geometry + Depth Anything V2": True}
    fusions, results = {}, {}
    for name, use_depth in configs.items():
        fusions[name] = calibrate(cal, use_depth, args.eps_flat, args.far_target, args.frr_target)
        results[name] = evaluate(test, fusions[name], use_depth, args.eps_flat)

    prefix = "SYNTHETIC_" if synthetic else ""
    args.out_dir.mkdir(parents=True, exist_ok=True)
    table = markdown(results, fusions, synthetic, warnings, (len(cal), len(test)))
    (args.out_dir / f"{prefix}ablation.md").write_text(table, encoding="utf-8")
    (args.out_dir / f"{prefix}ablation.json").write_text(
        json.dumps({"synthetic": synthetic, "results": results,
                    "fusions": {k: asdict(v) for k, v in fusions.items()}}, indent=2), encoding="utf-8")
    scatter(rows, args.out_dir / f"{prefix}scatter_rH_vs_rho.png", synthetic)
    print(table)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
