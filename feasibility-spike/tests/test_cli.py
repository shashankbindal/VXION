"""CLI behaviour: SYNTHETIC stamping/refusals and an end-to-end run (real ONNX model if fetched)."""
from __future__ import annotations

import json
from pathlib import Path

import numpy as np
import pytest

import evaluate_ablation
import extract_flow_depth
from synth import make_dataset

MODEL = Path(__file__).resolve().parents[1] / "models" / "depth_anything_v2_small.onnx"


def fake_row(i, label, split, scene, synthetic=True, device="d"):
    return {"clip_id": f"c{i}", "label": label, "split": split, "scene": scene, "device": device,
            "synthetic": synthetic, "rotation_source": "gyro", "gate_pass": True, "gate_reason": "ok",
            "r_h_roi": 20.0 if label == "real" else 0.1, "rho_s": 0.8 if label == "real" else 0.0,
            "depth_variance": 0.2, "trans_px": 100.0, "geometry_ms": 100.0, "depth_ms": 300.0}


def write_rows(path, rows):
    path.write_text("\n".join(json.dumps(r) for r in rows), encoding="utf-8")
    return path


def balanced(synthetic=True, test_scene_suffix=""):
    rows = []
    for split in ("calibration", "test"):
        for k, label in enumerate(("real", "replay") * 2):
            rows.append(fake_row(len(rows), label, split, f"{split}{test_scene_suffix}{k}", synthetic))
    return rows


def test_evaluator_refuses_synthetic_without_flag(tmp_path):
    with pytest.raises(SystemExit):
        evaluate_ablation.main(["--rows", str(write_rows(tmp_path / "r.jsonl", balanced())), "--out-dir", str(tmp_path)])


def test_evaluator_stamps_synthetic_outputs(tmp_path):
    rows = write_rows(tmp_path / "r.jsonl", balanced())
    evaluate_ablation.main(["--rows", str(rows), "--out-dir", str(tmp_path), "--allow-synthetic"])
    assert "SYNTHETIC" in (tmp_path / "SYNTHETIC_ablation.md").read_text(encoding="utf-8").splitlines()[0]
    assert (tmp_path / "SYNTHETIC_scatter_rH_vs_rho.png").stat().st_size > 0
    assert json.loads((tmp_path / "SYNTHETIC_ablation.json").read_text(encoding="utf-8"))["synthetic"] is True


def test_evaluator_refuses_mixed_synthetic_and_real(tmp_path):
    rows = balanced()
    rows[0]["synthetic"] = False
    with pytest.raises(SystemExit, match="mix"):
        evaluate_ablation.main(["--rows", str(write_rows(tmp_path / "r.jsonl", rows)), "--out-dir", str(tmp_path), "--allow-synthetic"])


def test_evaluator_rejects_scene_leak_across_splits(tmp_path):
    rows = balanced(synthetic=False)
    rows[-1]["scene"] = rows[0]["scene"]
    with pytest.raises(SystemExit, match="leak"):
        evaluate_ablation.main(["--rows", str(write_rows(tmp_path / "r.jsonl", rows)), "--out-dir", str(tmp_path)])


def test_real_rows_are_not_stamped(tmp_path):
    rows = write_rows(tmp_path / "r.jsonl", balanced(synthetic=False))
    evaluate_ablation.main(["--rows", str(rows), "--out-dir", str(tmp_path)])
    assert not (tmp_path / "SYNTHETIC_ablation.md").exists()
    assert "SYNTHETIC" not in (tmp_path / "ablation.md").read_text(encoding="utf-8")


@pytest.mark.skipif(not MODEL.exists(), reason="run fetch_model.py first")
def test_end_to_end_synthetic_with_real_onnx_model(tmp_path):
    data = tmp_path / "data"
    make_dataset.main(["--out", str(data)])
    rows = tmp_path / "rows.jsonl"
    extract_flow_depth.main(["--manifest", str(data / "manifest.csv"), "--model", str(MODEL), "--out", str(rows)])
    parsed = [json.loads(line) for line in rows.read_text(encoding="utf-8").splitlines()]
    assert len(parsed) == 12 and all(r["synthetic"] and r["gate_pass"] for r in parsed)
    assert np.isfinite([r["rho_s"] for r in parsed]).all()
    evaluate_ablation.main(["--rows", str(rows), "--out-dir", str(tmp_path / "out"), "--allow-synthetic"])
    assert (tmp_path / "out" / "SYNTHETIC_ablation.md").exists()
