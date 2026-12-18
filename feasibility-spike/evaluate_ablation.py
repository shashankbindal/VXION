"""Ablation: Geometry-only vs Geometry+Depth. Tunes on the calibration split only, reports the test split only.

python evaluate_ablation.py --rows rows.jsonl --out-dir results/
Rows come from extract_flow_depth.py --manifest (needs label/device/scene/split). SYNTHETIC rows are refused
unless --allow-synthetic, and then every output is stamped SYNTHETIC.
"""
from __future__ import annotations

import argparse
import json
from dataclasses import asdict, replace
from pathlib import Path
from typing import Any

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402

from vixion_spike.artifact import (  # noqa: E402
    FEATURE_NAMES, FlagRule, artifact_flagged, calibrate_flag, extract_clip_features, fuse_with_geometry, separable_rules,
)
from vixion_spike.calibration import calibrate, calibrate_rho_veto, evaluate  # noqa: E402
from vixion_spike.config import DEFAULT_ROI, Params  # noqa: E402
from vixion_spike.pipeline import read_manifest  # noqa: E402
from vixion_spike.scoring import INSUFFICIENT, PASSED, RECAPTURE, verdict  # noqa: E402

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


def per_clip_table(test: list[dict], runs: dict[str, tuple[Any, bool]], eps_flat: float) -> list[str]:
    """Held-out verdict of every clip under every configuration, so a changed count can be traced to its clip."""
    short = {PASSED: "PASS", RECAPTURE: "RECAPTURE", INSUFFICIENT: "INSUFFICIENT"}
    lines = ["", "Held-out verdict per clip:", "",
             "| clip | label | r_H^ROI (px) | translation (px) | rho | depth variance | " + " | ".join(runs) + " |",
             "| :--- | :--- | ---: | ---: | ---: | ---: | " + " | ".join(":---" for _ in runs) + " |"]
    for r in sorted(test, key=lambda r: (r["label"], r["clip_id"])):
        num = lambda v, f: "n/a" if v is None else format(v, f)
        lines.append(f"| {r['clip_id']} | {r['label']} | {num(r['r_h_roi'], '.2f')} | {num(r['trans_px'], '.1f')} | {num(r['rho_s'], '.3f')} | "
                     f"{num(r['depth_variance'], '.4f')} | " + " | ".join(short[verdict(r, f, d, eps_flat)] for f, d in runs.values()) + " |")
    return lines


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


def attach_artifact_features(rows: list[dict], manifest: Path, cache: Path, roi) -> None:
    """Add moire_peak_ratio etc. to each row (native-resolution keyframes). Cached as JSON next to the results."""
    feats: dict[str, dict] = json.loads(cache.read_text(encoding="utf-8")) if cache.exists() else {}
    for spec in read_manifest(manifest):
        if spec.clip_id not in feats:
            f, info = extract_clip_features(spec.video, spec.gyro, roi)
            feats[spec.clip_id] = f.as_dict() | {"info": info}
            print(f"{spec.clip_id}: {f.as_dict()}")
    cache.write_text(json.dumps(feats, indent=2), encoding="utf-8")
    for r in rows:
        r.update({k: feats[r["clip_id"]][k] for k in FEATURE_NAMES})


def _metrics(pairs: list[tuple[str, str]]) -> dict[str, Any]:
    real = [v for lab, v in pairs if lab == "real"]
    replay = [v for lab, v in pairs if lab == "replay"]
    return {"n_real": len(real), "n_replay": len(replay), "far": replay.count(PASSED) / len(replay),
            "legit_pass_rate": real.count(PASSED) / len(real), "legit_flagged_recapture": real.count(RECAPTURE) / len(real),
            "replay_caught_rate": replay.count(RECAPTURE) / len(replay),
            "uncertain_rate": sum(v == INSUFFICIENT for _, v in pairs) / len(pairs)}


def artifact_ablation(cal: list[dict], test: list[dict], geo_fusion, eps_flat: float):
    """Geometry-only vs Geometry+Artifact. Every threshold comes from the calibration split."""
    configs: dict[str, tuple[list[FlagRule] | None, bool]] = {}   # name -> (rules, use_geometry)
    vote = separable_rules(cal)
    moire = calibrate_flag([r["moire_peak_ratio"] for r in cal if r["label"] == "real"],
                           [r["moire_peak_ratio"] for r in cal if r["label"] == "replay"], "moire_peak_ratio", direction=1)
    configs["Geometry only (r_H^ROI)"] = ([], True)
    configs["Artifact only: calibration-separable features (any vote)"] = (vote, False)
    configs["Artifact only: moire_peak_ratio (zero false flags on calibration)"] = ([moire], False)
    configs["Geometry AND artifact (any-vote set)"] = (vote, True)
    configs["Geometry AND artifact (moire_peak_ratio)"] = ([moire], True)
    results = {}
    for name, (rules, use_geo) in configs.items():
        pairs = []
        for r in test:
            flagged = artifact_flagged(r, rules)
            geo = verdict(r, geo_fusion, False, eps_flat) if use_geo else PASSED
            pairs.append((r["label"], fuse_with_geometry(geo, flagged)))
        results[name] = _metrics(pairs)
    return results, {"any_vote_rules": vote, "moire_rule": moire}, {n: calibrate_flag(
        [r[n] for r in cal if r["label"] == "real"], [r[n] for r in cal if r["label"] == "replay"], n) for n in FEATURE_NAMES}


def artifact_markdown(results, rules, per_feature, cal, test, geo_fusion, eps_flat, roi) -> str:
    L = ["# Screen-artifact second signal: held-out ablation", "",
         f"Calibration clips: {len(cal)}, test clips: {len(test)}. All thresholds fitted on the calibration split only. "
         f"ROI {roi}; features on native-resolution (1200x1600) sharpest sweep keyframes, mean of 3.", "",
         "| Configuration | FAR (replays passed) | Legit pass rate | Legit flagged RECAPTURE | Replays caught | Uncertain rate |",
         "| :--- | :--- | :--- | :--- | :--- | :--- |"]
    for n, m in results.items():
        L.append(f"| {n} | {m['far']:.1%} ({m['n_replay']} replays) | {m['legit_pass_rate']:.1%} ({m['n_real']} real) | "
                 f"{m['legit_flagged_recapture']:.1%} | {m['replay_caught_rate']:.1%} | {m['uncertain_rate']:.1%} |")
    L += ["", "Fusion form: verdict = RECAPTURE if artifact flag else geometry verdict (geometry PASS AND no flag). "
          "A flag can only remove a pass; it can never create one, so it cannot raise FAR.", "",
          f"Geometry operating point (calibration): `{geo_fusion}`", "",
          "## Calibration-split rules", "",
          "| Feature | direction (screen) | threshold | perfectly separates calibration? | used in any-vote set |",
          "| :--- | :--- | :--- | :--- | :--- |"]
    used = {r.feature for r in rules["any_vote_rules"]}
    for n, r in per_feature.items():
        L.append(f"| {n} | {'high' if r.direction > 0 else 'low'} | {r.threshold:.4g} | "
                 f"{'yes' if r.separable_on_calibration else 'no'} | {'yes' if n in used else 'no'} |")
    L.append(f"\nmoire rule (direction fixed a priori: high): flag if > {rules['moire_rule'].threshold:.4g}\n")
    L += ["## Per-clip features (native-res, sharpest 3 sweep frames)", "",
          "| clip | split | label | r_H^ROI | geometry verdict | " + " | ".join(FEATURE_NAMES) + " | any-vote flag | moire flag |",
          "| :--- | :--- | :--- | ---: | :--- | " + " | ".join("---:" for _ in FEATURE_NAMES) + " | :--- | :--- |"]
    for r in sorted(cal + test, key=lambda r: (r["split"], r["label"], r["clip_id"])):
        L.append(f"| {r['clip_id']} | {r['split']} | {r['label']} | {r['r_h_roi']:.2f} | "
                 f"{verdict(r, geo_fusion, False, eps_flat)} | " + " | ".join(f"{r[n]:.4g}" for n in FEATURE_NAMES)
                 + f" | {artifact_flagged(r, rules['any_vote_rules'])} | {artifact_flagged(r, [rules['moire_rule']])} |")
    L += ["", "## Caveats (read before quoting any number)", "",
          "- 8 calibration + 8 test clips, one replay screen (a laptop IPS panel), one phone. Rates move in steps of 25% per test class.",
          "- The laptop appears in BOTH splits (only the scenes are disjoint): any feature can be memorising that screen.",
          "- Geometry-only already scores FAR 0% / legit pass 100% on this test split, so there is no headroom: this data cannot "
          "show that the artifact adds anything, only that it does not hurt.",
          "- Only chroma_hf_ratio separates the calibration split perfectly; moire separates 2 of 4 calibration replays and only "
          "reaches 4/4 on test because the threshold (40.3, the largest real value) sits 4.5% below replay_08 (42.1) and 6% above real_10 (38.1). "
          "That is a coin-flip margin, not a reliable detector.",
          "- chroma_hf_ratio is plausibly confounded: a replayed photo shown on a screen has already passed through image "
          "compression/chroma subsampling, which lowers chroma detail independent of any physical screen cue. A print, "
          "a different panel or a sharper source image could behave differently.",
          "- The cues depend on distance, viewing angle and focus relative to the panel pixel pitch; none were varied here.",
          "- Features need the native-resolution keyframe crop. Ad hoc check (not produced by this script): moire_peak_ratio on the "
          "same frames downscaled to 480x640 drops replay_04/05/10 from 323/400/355 to 43/53/64, overlapping the real clips (21-43). "
          "An Android port must keep the full-resolution ROI crop.",
          "- I looked at the per-clip feature values (both splits) before fixing the evaluator design; thresholds themselves are "
          "calibration-only, but the choice of features/rules was not blind. Treat results as exploratory.",
          "- A trained classifier is out of scope: there is no clean training data (public replay datasets are face-liveness only)."]
    return "\n".join(L) + "\n"


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--rows", type=Path, required=True)
    p.add_argument("--out-dir", type=Path, default=Path("results"))
    p.add_argument("--far-target", type=float, default=0.0, help="max FAR allowed on the calibration split")
    p.add_argument("--frr-target", type=float, default=0.0, help="max legit clips flagged RECAPTURE on calibration")
    p.add_argument("--eps-flat", type=float, default=Params().eps_flat)
    p.add_argument("--allow-synthetic", action="store_true")
    p.add_argument("--with-artifact", action="store_true",
                   help="also evaluate the optional native-resolution screen-artifact signal (needs --manifest)")
    p.add_argument("--manifest", type=Path, help="clip manifest (same as extract_flow_depth.py); required with --with-artifact")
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
    geometry = fusions["Geometry only (r_H^ROI)"]
    veto_name = "Geometry + depth veto (depth can only downgrade a pass)"
    try:
        fusions[veto_name] = replace(geometry, rho_veto=calibrate_rho_veto(cal, args.eps_flat))
        results[veto_name] = evaluate(test, fusions[veto_name], False, args.eps_flat)
    except ValueError as err:
        warnings.append(f"no depth-veto configuration: {err}")
    relief_off = replace(geometry, min_relief_ratio=0.0)
    results["Geometry only, low-relief gate off (reference)"] = evaluate(test, relief_off, False, args.eps_flat)

    if args.with_artifact:
        if not args.manifest:
            raise SystemExit("--with-artifact needs --manifest")
        if synthetic:
            raise SystemExit("--with-artifact is only meaningful on real recordings")
        args.out_dir.mkdir(parents=True, exist_ok=True)
        attach_artifact_features(rows, args.manifest, args.out_dir / "artifact_features.json", DEFAULT_ROI)
        a_res, a_rules, a_feat = artifact_ablation(cal, test, fusions["Geometry only (r_H^ROI)"], args.eps_flat)
        md = artifact_markdown(a_res, a_rules, a_feat, cal, test, fusions["Geometry only (r_H^ROI)"], args.eps_flat, DEFAULT_ROI)
        (args.out_dir / "ablation_artifact.md").write_text(md, encoding="utf-8")
        print(md)

    prefix = "SYNTHETIC_" if synthetic else ""
    args.out_dir.mkdir(parents=True, exist_ok=True)
    runs = {"geometry": (geometry, False), "geometry, relief gate off": (relief_off, False),
            "geometry + depth (fused)": (fusions["Geometry + Depth Anything V2"], True)}
    if veto_name in fusions:
        runs["depth veto"] = (fusions[veto_name], False)
    table = markdown(results, fusions, synthetic, warnings, (len(cal), len(test)))
    table += "\n".join(per_clip_table(test, runs, args.eps_flat)) + "\n"
    (args.out_dir / f"{prefix}ablation.md").write_text(table, encoding="utf-8")
    (args.out_dir / f"{prefix}ablation.json").write_text(
        json.dumps({"synthetic": synthetic, "results": results,
                    "fusions": {k: asdict(v) for k, v in fusions.items()}}, indent=2), encoding="utf-8")
    scatter(rows, args.out_dir / f"{prefix}scatter_rH_vs_rho.png", synthetic)
    print(table)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
