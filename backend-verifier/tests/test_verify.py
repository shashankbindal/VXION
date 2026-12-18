import base64
import re

from app.attestation import challenge_matches
from tests.conftest import request_nonce
from tests.device import JPEG, Device


def post_verify(client, payload):
    response = client.post("/api/v1/verify", json=payload)
    assert response.status_code == 200, response.text
    return response.json()


def test_challenge_shape(client):
    body = client.post("/api/v1/challenge", json={"claim_id": "CLM-1", "order_value_inr": 2500}).json()
    assert re.fullmatch(r"[0-9a-f]{64}", body["nonce"])
    assert body["expires_at_utc"].endswith("Z")
    assert body["claim_id"] == "CLM-1"


def test_happy_path(client, device):
    nonce = request_nonce(client)
    record = post_verify(client, device.submission("CLM-1", nonce))
    assert record["verified"] is True
    assert record["reason"] == "OK"
    assert record["nonce_ok"] and record["signature_valid"]
    assert record["verdict"] == "CAPTURE_CHECKS_PASSED"
    assert record["attestation"] == "absent"
    assert record["attestation_challenge_match"] is None

    claims = client.get("/api/v1/claims").json()
    assert [c["id"] for c in claims] == [record["id"]]
    image = client.get(record["image_url"])
    assert image.content == JPEG and image.headers["content-type"] == "image/jpeg"


def test_replayed_nonce(client, device):
    nonce = request_nonce(client)
    assert post_verify(client, device.submission("CLM-1", nonce))["verified"]
    replay = post_verify(client, device.submission("CLM-1", nonce))
    assert replay["reason"] == "NONCE_REUSED" and not replay["nonce_ok"] and not replay["verified"]
    assert replay["signature_valid"] is True  # signature itself is fine; only the nonce is spent


def test_expired_nonce(client, clock, device):
    nonce = request_nonce(client)
    clock.now += 301
    record = post_verify(client, device.submission("CLM-1", nonce))
    assert record["reason"] == "NONCE_EXPIRED" and not record["nonce_ok"]


def test_wrong_claim_id_does_not_burn_nonce(client, device):
    nonce = request_nonce(client, "CLM-1")
    wrong = post_verify(client, device.submission("CLM-2", nonce))
    assert wrong["reason"] == "NONCE_CLAIM_MISMATCH"
    assert post_verify(client, device.submission("CLM-1", nonce))["verified"]


def test_unknown_nonce(client, device):
    record = post_verify(client, device.submission("CLM-1", "ab" * 32))
    assert record["reason"] == "NONCE_UNKNOWN"


def test_one_byte_telemetry_tamper_in_transit(client, device):
    nonce = request_nonce(client)
    payload = device.submission("CLM-1", nonce)
    payload["telemetry"]["device"]["model"] = "Test Devicf"  # 1-byte change after signing
    record = post_verify(client, payload)
    assert record["reason"] == "SIGNATURE_INVALID" and not record["signature_valid"]
    assert record["nonce_ok"] is True


def test_one_byte_jpeg_tamper(client, device):
    nonce = request_nonce(client)
    payload = device.submission("CLM-1", nonce)
    jpeg = bytearray(JPEG)
    jpeg[100] ^= 0x01
    payload["keyframe_jpeg_b64"] = base64.b64encode(bytes(jpeg)).decode()
    record = post_verify(client, payload)
    assert record["reason"] == "SIGNATURE_INVALID" and not record["signature_valid"]


def test_signature_from_other_key(client, device):
    nonce = request_nonce(client)
    forged = Device().submission("CLM-1", nonce)
    forged["attestation_cert_chain_b64"] = device.chain_b64  # signature does not match this leaf
    record = post_verify(client, forged)
    assert record["reason"] == "SIGNATURE_INVALID"


def test_unsigned_verdict_must_match_telemetry(client, device):
    nonce = request_nonce(client)
    payload = device.submission("CLM-1", nonce)
    payload["verdict"] = "RECAPTURE_SUSPECTED"
    record = post_verify(client, payload)
    assert record["reason"] == "TELEMETRY_MISMATCH" and record["signature_valid"]


def test_unsigned_device_must_match_telemetry(client, device):
    nonce = request_nonce(client)
    payload = device.submission("CLM-1", nonce)
    payload["device"]["model"] = "Spoofed Flagship"  # shown to merchants, so it must be the signed value
    record = post_verify(client, payload)
    assert record["reason"] == "TELEMETRY_MISMATCH" and record["signature_valid"]


def test_broken_chain(client, device):
    nonce = request_nonce(client)
    payload = device.submission("CLM-1", nonce)
    payload["attestation_cert_chain_b64"] = [device.chain_b64[0], device.chain_b64[0]]
    assert post_verify(client, payload)["reason"] == "CERT_CHAIN_INVALID"


def test_key_attestation_present_and_matching(client):
    nonce = request_nonce(client)
    device = Device(attestation_challenge=bytes.fromhex(nonce))
    record = post_verify(client, device.submission("CLM-1", nonce))
    assert record["verified"]
    assert record["attestation"] == "present"
    assert record["attestation_challenge_match"] is True
    assert record["attestation_security_level"] == "TRUSTED_ENVIRONMENT"


def test_key_attestation_challenge_mismatch(client):
    nonce = request_nonce(client)
    device = Device(attestation_challenge=b"\x01" * 32)
    record = post_verify(client, device.submission("CLM-1", nonce))
    assert record["attestation"] == "present"
    assert record["attestation_challenge_match"] is False
    assert record["reason"] == "ATTESTATION_CHALLENGE_MISMATCH"


def test_challenge_match_accepts_raw_or_hex_ascii():
    nonce = "ab" * 32
    assert challenge_matches(bytes.fromhex(nonce), nonce)
    assert challenge_matches(nonce.encode(), nonce)
    assert not challenge_matches(b"x", nonce)


def test_rejects_non_jpeg(client, device):
    nonce = request_nonce(client)
    payload = device.submission("CLM-1", nonce)
    payload["keyframe_jpeg_b64"] = base64.b64encode(b"not a jpeg").decode()
    assert client.post("/api/v1/verify", json=payload).status_code == 422


def test_demo_tamper_endpoint_flips_signature(client, device):
    record = post_verify(client, device.submission("CLM-1", request_nonce(client)))
    assert record["verified"]
    tampered = client.post(f"/api/v1/claims/{record['id']}/tamper").json()
    assert tampered["tampered"] is True
    assert tampered["signature_valid"] is False and tampered["verified"] is False
    assert tampered["reason"] == "SIGNATURE_INVALID"
    assert tampered["payload_sha256"] != record["payload_sha256"]
    assert client.post(f"/api/v1/claims/{record['id']}/tamper").status_code == 409
    assert client.post("/api/v1/claims/missing/tamper").status_code == 404


def test_tamper_endpoint_disabled_without_demo_flag(tmp_path, clock):
    from fastapi.testclient import TestClient

    from app.config import Settings
    from app.main import create_app

    with TestClient(create_app(Settings(db_path=tmp_path / "x.db", demo=False), clock)) as c:
        assert c.post("/api/v1/claims/anything/tamper").status_code == 404


def test_cors_allows_console_origin(client):
    response = client.options(
        "/api/v1/claims",
        headers={"Origin": "http://localhost:3000", "Access-Control-Request-Method": "GET"},
    )
    assert response.headers["access-control-allow-origin"] == "http://localhost:3000"


def test_openapi_snapshot_is_current(tmp_path, clock):
    import json
    from pathlib import Path

    from app.config import Settings
    from app.main import create_app

    live = create_app(Settings(db_path=tmp_path / "o.db", demo=True), clock).openapi()
    snapshot = json.loads(Path("openapi.json").read_text(encoding="utf-8"))
    assert live == snapshot, "regenerate openapi.json (see README)"


def test_capture_label_is_signed_stored_and_returned(client, device):
    record = post_verify(client, device.submission("CLM-1", request_nonce(client), capture_label="screen_replay"))
    assert record["verified"] and record["capture_label"] == "screen_replay"
    assert client.get(f"/api/v1/claims/{record['id']}").json()["capture_label"] == "screen_replay"


def test_capture_label_absent_in_normal_flow(client, device):
    record = post_verify(client, device.submission("CLM-1", request_nonce(client)))
    assert record["verified"] and record["capture_label"] is None


# Diagnostics as signed by builds before `compensated_horizontal_px` existed; the signals bag is schemaless, so the new
# optional field needs no schema change and an older claim must keep verifying byte for byte.
OLD_DIAGNOSTICS = {"slide_ms": 3200, "observed_horizontal_px": 11.0, "translation_px": 179.0, "gyro_rotation_deg": 22.2}


def test_diagnostics_without_compensated_horizontal_movement_still_verify(client, device):
    record = post_verify(client, device.submission("CLM-1", request_nonce(client), capture_diagnostics=OLD_DIAGNOSTICS))
    assert record["verified"] and record["signals"]["capture_diagnostics"] == OLD_DIAGNOSTICS


def test_compensated_horizontal_movement_is_signed_and_returned(client, device):
    diagnostics = OLD_DIAGNOSTICS | {"compensated_horizontal_px": 61.2346}
    record = post_verify(client, device.submission("CLM-1", request_nonce(client), capture_diagnostics=diagnostics))
    assert record["verified"] and record["signals"]["capture_diagnostics"]["compensated_horizontal_px"] == 61.2346

    forged = device.submission("CLM-2", request_nonce(client, "CLM-2"), capture_diagnostics=diagnostics)
    forged["signals"] = {**forged["signals"], "capture_diagnostics": diagnostics | {"compensated_horizontal_px": 99.0}}  # unsigned copy edited
    assert post_verify(client, forged)["reason"] == "TELEMETRY_MISMATCH"


def test_unsigned_capture_label_must_match_telemetry(client, device):
    payload = device.submission("CLM-1", request_nonce(client), capture_label="screen_replay")
    payload["capture_label"] = "real"  # relabelled after signing
    record = post_verify(client, payload)
    assert record["reason"] == "TELEMETRY_MISMATCH" and record["signature_valid"]
    assert record["capture_label"] is None


def test_capture_label_added_outside_the_signature_is_rejected(client, device):
    payload = device.submission("CLM-1", request_nonce(client))
    payload["capture_label"] = "real"
    record = post_verify(client, payload)
    assert record["reason"] == "TELEMETRY_MISMATCH" and record["capture_label"] is None


def test_unknown_capture_label_is_malformed(client, device):
    payload = device.submission("CLM-1", request_nonce(client), capture_label="fake")
    assert client.post("/api/v1/verify", json=payload).status_code == 422


def test_database_from_before_capture_label_is_migrated(tmp_path, clock, device):
    import sqlite3

    from fastapi.testclient import TestClient

    from app.config import Settings
    from app.main import create_app
    from app.store import _SCHEMA

    db_path = tmp_path / "old.db"
    with sqlite3.connect(db_path) as db:
        db.executescript(_SCHEMA.replace(",\n    capture_label TEXT", ""))
        assert "capture_label" not in {r[1] for r in db.execute("PRAGMA table_info(claims)")}
    with TestClient(create_app(Settings(db_path=db_path, demo=True), clock)) as c:
        record = post_verify(c, device.submission("CLM-1", request_nonce(c), capture_label="real"))
        assert record["capture_label"] == "real"
