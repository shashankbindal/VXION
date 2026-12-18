"""Cross-module contract: golden files in ../contracts, shared with android-app's ContractVectorsTest."""

import base64
import json
from pathlib import Path

import pytest
from cryptography.hazmat.primitives.serialization import load_der_public_key

from app.canonical import canonical_json, payload_digest
from tests.device import attested_chain_b64

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts"
VECTORS = json.loads((CONTRACTS / "canonical_vectors.json").read_text(encoding="utf-8"))["vectors"]
CLAIM = json.loads((CONTRACTS / "android_claim_vector.json").read_text(encoding="utf-8"))
LABELLED = json.loads((CONTRACTS / "android_claim_vector_labelled.json").read_text(encoding="utf-8"))
FRAMES = json.loads((CONTRACTS / "android_claim_vector_frames.json").read_text(encoding="utf-8"))
CLAIMS = pytest.mark.parametrize("claim", [CLAIM, LABELLED, FRAMES], ids=["unlabelled", "labelled", "evidence_frames"])


@pytest.mark.parametrize("vector", VECTORS, ids=lambda v: v["input"][:40])
def test_canonical_json_golden_vectors(vector):
    canon = canonical_json(json.loads(vector["input"]))
    assert canon.hex() == vector["canonical_utf8_hex"]


@CLAIMS
def test_kotlin_request_canonicalises_to_the_bytes_kotlin_signed(claim):
    CLAIM = claim
    body = json.loads(CLAIM["verify_request_json"])
    jpeg = base64.b64decode(body["keyframe_jpeg_b64"])
    canon = canonical_json(body["telemetry"])
    assert canon.hex() == CLAIM["canonical_telemetry_hex"]
    assert payload_digest(jpeg, canon).hex() == CLAIM["payload_digest_hex"]


@CLAIMS
def test_kotlin_signed_request_verifies_end_to_end(client, monkeypatch, claim):
    """Posts the byte-exact body Kotlin produced; only the placeholder chain is swapped for a test chain
    whose leaf carries the Kotlin public key and a Key Attestation challenge of the hex-decoded nonce."""
    CLAIM = claim
    body = json.loads(CLAIM["verify_request_json"])
    nonce, claim_id = body["nonce"], body["claim_id"]
    monkeypatch.setattr("app.service.secrets.token_hex", lambda _: nonce)
    assert client.post("/api/v1/challenge", json={"claim_id": claim_id, "order_value_inr": 2500}).json()["nonce"] == nonce

    public_key = load_der_public_key(base64.b64decode(CLAIM["public_key_spki_b64"]))
    chain = json.dumps(attested_chain_b64(public_key, bytes.fromhex(nonce)))
    raw = CLAIM["verify_request_json"].replace(json.dumps([CLAIM["chain_placeholder"]]), chain)
    assert raw != CLAIM["verify_request_json"]

    response = client.post("/api/v1/verify", content=raw.encode("utf-8"), headers={"content-type": "application/json"})
    record = response.json()
    assert response.status_code == 200, record
    assert record["reason"] == "OK" and record["verified"] is True
    assert record["payload_sha256"] == CLAIM["payload_digest_hex"]
    assert record["attestation_challenge_match"] is True
    assert record["device"] == body["device"]
    assert record["signals"] == body["signals"] == body["telemetry"]["signals"]
    assert record["capture_label"] == body["telemetry"].get("capture_label") == body.get("capture_label")
    signed_frames = body["telemetry"].get("evidence_frames")
    assert [(f["sha256"], f["offset_ms"]) for f in record["evidence_frames"] or []] == [
        (f["sha256"], f["offset_ms"]) for f in signed_frames or []
    ]
    if signed_frames:
        steps = {step["id"]: step["status"] for step in record["integrity"]["steps"]}
        assert steps["EVIDENCE_FRAMES"] == "PASSED"
        for info, b64 in zip(record["evidence_frames"], body["evidence_frames_jpeg_b64"], strict=True):
            assert client.get(info["url"]).content == base64.b64decode(b64)


def test_unlabelled_kotlin_claim_carries_no_label_key():
    body = json.loads(CLAIM["verify_request_json"])
    assert "evidence_frames" not in body["telemetry"] and "evidence_frames_jpeg_b64" not in body
    assert "capture_label" not in body and "capture_label" not in body["telemetry"]
    assert "capture_diagnostics" not in body["telemetry"]["signals"]
    diagnostics = json.loads(LABELLED["verify_request_json"])["telemetry"]["signals"]["capture_diagnostics"]
    assert diagnostics["deciding_check"]["id"] == "HOMOGRAPHY_SANITY"
    assert diagnostics["residual_limit_px"] == 100.0
    assert diagnostics["compensated_horizontal_px"] == 57.2346
    assert json.loads(LABELLED["verify_request_json"])["telemetry"]["capture_label"] == "screen_replay"
