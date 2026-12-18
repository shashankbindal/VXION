"""Generate a SYNTHETIC clip set + manifest.csv (every row flagged synthetic=1) for end-to-end CLI checks."""
from __future__ import annotations

import argparse
import csv
from pathlib import Path

from .scenes import SceneKind, make_scene, write_clip

PLAN: list[tuple[str, SceneKind, str, str, str]] = []  # (label, kind, device, scene, split)
for i in range(6):
    split = "calibration" if i < 3 else "test"
    PLAN.append(("real", "layered", f"synth_dev{i % 2}", f"synth_scene_real{i}", split))
    PLAN.append(("replay", "planar" if i % 2 == 0 else "screen_on_desk", f"synth_dev{i % 2}", f"synth_scene_replay{i}", split))


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--out", type=Path, default=Path("synthetic_data"))
    args = p.parse_args(argv)
    args.out.mkdir(parents=True, exist_ok=True)
    with (args.out / "manifest.csv").open("w", newline="", encoding="utf-8") as fh:
        writer = csv.writer(fh)
        writer.writerow(["clip_id", "video", "gyro", "label", "device", "scene", "split", "synthetic"])
        for n, (label, kind, device, scene, split) in enumerate(PLAN):
            clip_id = f"SYNTHETIC_{label}_{n:02d}"
            write_clip(make_scene(kind, seed=n), args.out / f"{clip_id}.mp4", args.out / f"{clip_id}.csv", hold_end_frames=30)
            writer.writerow([clip_id, f"{clip_id}.mp4", f"{clip_id}.csv", label, device, scene, split, 1])
    print(f"SYNTHETIC dataset written to {args.out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
