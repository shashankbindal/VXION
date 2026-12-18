"""Download Depth Anything V2 Small (ONNX, fp32) from the Hugging Face hub.

Source repo: onnx-community/depth-anything-v2-small (single-file onnx/model.onnx, ~99 MB).
Weights: depth-anything/Depth-Anything-V2-Small, licensed Apache-2.0 (Base/Large/Giant are CC-BY-NC-4.0).
"""
from __future__ import annotations

import argparse
import hashlib
import urllib.request
from pathlib import Path

REPO = "onnx-community/depth-anything-v2-small"
FILE = "onnx/model.onnx"
URL = f"https://huggingface.co/{REPO}/resolve/main/{FILE}"


def fetch(dest: Path) -> str:
    dest.parent.mkdir(parents=True, exist_ok=True)
    tmp = dest.with_suffix(".part")
    with urllib.request.urlopen(URL) as resp, tmp.open("wb") as fh:  # noqa: S310 - fixed https URL
        while chunk := resp.read(1 << 20):
            fh.write(chunk)
    tmp.replace(dest)
    return hashlib.sha256(dest.read_bytes()).hexdigest()


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--dest", type=Path, default=Path("models/depth_anything_v2_small.onnx"))
    args = p.parse_args()
    if args.dest.exists():
        print(f"already present: {args.dest}")
        return 0
    print(f"downloaded {args.dest} sha256={fetch(args.dest)}  (license: Apache-2.0, source: {URL})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
