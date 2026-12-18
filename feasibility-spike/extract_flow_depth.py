"""Phase 0 extractor: video (+gyro) + ROI -> one JSON row per clip (JSON Lines).

Single clip:  python extract_flow_depth.py --video a.mp4 [--gyro a.csv] --roi 0.25,0.25,0.5,0.5
Batch:        python extract_flow_depth.py --manifest clips/manifest.csv --camera-info clips/camera_info.json --out rows.jsonl
Frames are area-resampled to the app's 480x640 portrait analysis frame (4:3 recordings only) and cut to the app's
sweep window. Depth is skipped (null fields) unless --model points to the Depth Anything V2 ONNX (see fetch_model.py).
"""
from __future__ import annotations

import argparse
import json
import sys
from dataclasses import replace
from pathlib import Path

from vixion_spike.config import DEFAULT_ROI, ROI, Params
from vixion_spike.depth import DepthAnythingV2
from vixion_spike.pipeline import ClipSpec, hfov_from_camera_info, process_clip, read_manifest


def parse_roi(text: str) -> ROI:
    x, y, w, h = (float(v) for v in text.split(","))
    return x, y, w, h


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    src = p.add_mutually_exclusive_group(required=True)
    src.add_argument("--video", type=Path)
    src.add_argument("--manifest", type=Path)
    p.add_argument("--gyro", type=Path, help="CSV timestamp,wx,wy,wz; omit for the flagged RANSAC fallback")
    p.add_argument("--gyro-frame", choices=["android", "camera"], default="android")
    p.add_argument("--roi", type=parse_roi, default=DEFAULT_ROI, help="normalised x,y,w,h (default 0.25,0.25,0.5,0.5)")
    p.add_argument("--camera-info", type=Path,
                   help="camera_info.json from the Android recorder; its hfov_portrait_deg replaces the 65 deg placeholder")
    p.add_argument("--model", type=Path, help="Depth Anything V2 Small ONNX; omit to skip depth")
    p.add_argument("--depth-short-side", type=int, default=Params().depth_short_side,
                   help="depth input short side in px, aspect kept, snapped to 14 (default: the app's 252)")
    p.add_argument("--out", type=Path, help="JSONL output (default stdout)")
    args = p.parse_args(argv)

    params = Params(depth_short_side=args.depth_short_side)
    if args.camera_info:
        params = replace(params, hfov_deg=hfov_from_camera_info(args.camera_info))
    depth_fn = DepthAnythingV2(args.model, params.depth_short_side) if args.model else None
    specs = read_manifest(args.manifest) if args.manifest else [ClipSpec(args.video.stem, args.video, args.gyro)]
    sink = args.out.open("w", encoding="utf-8") if args.out else sys.stdout
    try:
        for spec in specs:
            row = process_clip(spec, depth_fn, args.roi, params, gyro_frame=args.gyro_frame, depth_backend="ONNX_CPU")
            sink.write(json.dumps(row) + "\n")
            print(f"{row['clip_id']}: gate={row['gate_reason']} r_H={row['r_h_roi']} rho={row['rho_s']}", file=sys.stderr)
    finally:
        if args.out:
            sink.close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
