"""Canonical payload encoding shared by device and verifier."""

import hashlib
import json
from typing import Any


def canonical_json(telemetry: dict[str, Any]) -> bytes:
    """Sorted keys, compact separators, UTF-8."""
    return json.dumps(
        telemetry, sort_keys=True, separators=(",", ":"), ensure_ascii=False
    ).encode("utf-8")


def payload_digest(jpeg: bytes, telemetry_json: bytes) -> bytes:
    """h = SHA-256(JPEG bytes || canonical telemetry JSON)."""
    return hashlib.sha256(jpeg + telemetry_json).digest()
