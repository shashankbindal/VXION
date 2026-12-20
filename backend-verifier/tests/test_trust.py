"""Attestation anchoring, typed rejections, the integrity record and abuse protection."""

import base64
import datetime as dt
import hashlib
import sqlite3
from contextlib import contextmanager

import pytest
from cryptography.hazmat.primitives.asymmetric import ec
from fastapi.testclient import TestClient

from app.canonical import canonical_json
from app.config import Settings
from app.main import create_app
from tests.conftest import request_nonce, sign_in_as_admin
from tests.device import JPEG, Device, root_pem

URL = "/api/v1/verify"


@contextmanager
def make_client(tmp_path, clock, **settings):
    with TestClient(create_app(Settings(db_path=tmp_path / "t.db", demo=True, scrypt_n=2**4, **settings), clock)) as c:
        yield sign_in_as_admin(c)


def verify(client, payload):
    response = client.post(URL, json=payload)
    assert response.status_code == 200, response.text
    return response.json()


def steps(record):
    return {step["id"]: step for step in record["integrity"]["steps"]}


def at(clock):
    return dt.datetime.fromtimestamp(clock.now, dt.UTC)


def pin_root(tmp_path, clock):
    """A root key plus a PEM file pinning its certificate, as an operator would configure."""
    root_key = ec.generate_private_key(ec.SECP256R1())
    sample = Device(root_key=root_key, at=at(clock))
    path = tmp_path / "roots.pem"
    path.write_bytes(root_pem(sample.chain_b64))
    return root_key, path


def attested(client, **device_args):
    nonce = request_nonce(client)
    return nonce, Device(attestation_challenge=bytes.fromhex(nonce), **device_args)


# --- attestation trust levels -------------------------------------------------------------------


def test_attestation_without_roots_is_unanchored_not_trusted(client):
    nonce, device = attested(client)
    record = verify(client, device.submission("CLM-1", nonce))
    assert record["verified"] and record["attestation_trust"] == "UNANCHORED"
    assert steps(record)["ATTESTATION_ANCHOR"]["status"] == "SKIPPED"
    assert "no attestation roots configured" in steps(record)["ATTESTATION_ANCHOR"]["detail"]


def test_no_attestation_extension_is_absent(client, device):
    record = verify(client, device.submission("CLM-1", request_nonce(client)))
    assert record["verified"] and record["attestation_trust"] == "ABSENT"
    assert steps(record)["ATTESTATION_CHALLENGE"]["status"] == "SKIPPED"


def test_chain_anchored_to_pinned_root_is_trusted(tmp_path, clock):
    root_key, roots = pin_root(tmp_path, clock)
    with make_client(tmp_path, clock, attestation_roots_path=roots) as client:
        nonce, device = attested(client, root_key=root_key, at=at(clock))
        record = verify(client, device.submission("CLM-1", nonce))
    assert record["verified"] and record["attestation_trust"] == "TRUSTED"
    assert record["integrity"]["attestation_trust"] == "TRUSTED"
    assert steps(record)["ATTESTATION_ANCHOR"]["status"] == "PASSED"
    assert steps(record)["ATTESTATION_SECURITY_LEVEL"]["detail"] == "TRUSTED_ENVIRONMENT"


def test_chain_from_unpinned_root_is_rejected_but_signature_still_reported(tmp_path, clock):
    _, roots = pin_root(tmp_path, clock)
    with make_client(tmp_path, clock, attestation_roots_path=roots) as client:
        nonce, device = attested(client, at=at(clock))  # fresh, unpinned root
        record = verify(client, device.submission("CLM-1", nonce))
    assert record["reason"] == "CERT_CHAIN_INVALID" and not record["verified"]
    assert record["signature_valid"] is True
    assert record["attestation_trust"] == "UNTRUSTED"
    assert steps(record)["CERT_CHAIN"]["status"] == "PASSED"
    anchor = steps(record)["ATTESTATION_ANCHOR"]
    assert anchor["status"] == "FAILED" and anchor["reason"] == "CERT_CHAIN_INVALID"


def test_expired_certificate_is_not_anchored(tmp_path, clock):
    root_key, roots = pin_root(tmp_path, clock)
    with make_client(tmp_path, clock, attestation_roots_path=roots) as client:
        nonce, device = attested(client, root_key=root_key, at=at(clock) - dt.timedelta(days=30))
        record = verify(client, device.submission("CLM-1", nonce))
    assert record["reason"] == "CERT_CHAIN_INVALID"
    assert "validity period" in steps(record)["ATTESTATION_ANCHOR"]["detail"]


def test_software_key_is_flagged_even_when_anchored(tmp_path, clock):
    root_key, roots = pin_root(tmp_path, clock)
    with make_client(tmp_path, clock, attestation_roots_path=roots) as client:
        nonce, device = attested(client, root_key=root_key, at=at(clock), security_level=0)
        record = verify(client, device.submission("CLM-1", nonce))
    assert record["verified"] and record["attestation_trust"] == "SOFTWARE_ONLY"
    assert steps(record)["ATTESTATION_SECURITY_LEVEL"]["status"] == "WARNING"


def test_wrong_challenge_is_untrusted_and_typed(tmp_path, clock):
    root_key, roots = pin_root(tmp_path, clock)
    with make_client(tmp_path, clock, attestation_roots_path=roots) as client:
        nonce = request_nonce(client)
        device = Device(attestation_challenge=b"\x01" * 32, root_key=root_key, at=at(clock))
        record = verify(client, device.submission("CLM-1", nonce))
    assert record["reason"] == "ATTESTATION_CHALLENGE_MISMATCH" and record["attestation_trust"] == "UNTRUSTED"
    assert steps(record)["ATTESTATION_ANCHOR"]["status"] == "PASSED"


def test_unusable_roots_file_fails_startup(tmp_path, clock):
    bad = tmp_path / "bad.pem"
    bad.write_text("not a certificate")
    with pytest.raises(ValueError), make_client(tmp_path, clock, attestation_roots_path=bad):
        pass


# --- typed rejections and the integrity record --------------------------------------------------


def test_integrity_record_describes_a_clean_claim(client, device):
    record = verify(client, device.submission("CLM-1", request_nonce(client)))
    integrity = record["integrity"]
    telemetry = canonical_json(  # rebuilt independently of the service
        {
            "schema_version": "1.0.0", "claim_id": "CLM-1", "nonce": record["nonce"], "verdict": "CAPTURE_CHECKS_PASSED",
            "signals": record["signals"], "device": record["device"],
        }
    )
    assert integrity["payload_sha256"] == record["payload_sha256"] == hashlib.sha256(JPEG + telemetry).hexdigest()
    assert integrity["jpeg_sha256"] == hashlib.sha256(JPEG).hexdigest()
    assert integrity["telemetry_sha256"] == hashlib.sha256(telemetry).hexdigest()
    assert [s["id"] for s in integrity["steps"]] == [
        "NONCE_ISSUED", "NONCE_CLAIM_BOUND", "NONCE_UNUSED", "NONCE_FRESH", "CERT_CHAIN", "ATTESTATION_ANCHOR",
        "ATTESTATION_CHALLENGE", "ATTESTATION_SECURITY_LEVEL", "SIGNATURE", "TELEMETRY_BINDING", "EVIDENCE_FRAMES",
    ]
    assert all(s["status"] in ("PASSED", "SKIPPED") for s in integrity["steps"])
    assert client.get(f"/api/v1/claims/{record['id']}").json()["integrity"] == integrity


@pytest.mark.parametrize(
    ("setup", "reason", "failed_step", "skipped_after"),
    [
        ("unknown", "NONCE_UNKNOWN", "NONCE_ISSUED", "NONCE_CLAIM_BOUND"),
        ("other_claim", "NONCE_CLAIM_MISMATCH", "NONCE_CLAIM_BOUND", "NONCE_UNUSED"),
        ("reused", "NONCE_REUSED", "NONCE_UNUSED", "NONCE_FRESH"),
        ("expired", "NONCE_EXPIRED", "NONCE_FRESH", None),
    ],
)
def test_each_nonce_failure_is_typed_and_orders_the_steps(client, clock, device, setup, reason, failed_step, skipped_after):
    nonce = request_nonce(client, "CLM-1")
    claim_id = "CLM-1"
    if setup == "unknown":
        nonce = "cd" * 32
    elif setup == "other_claim":
        claim_id = "CLM-2"
    elif setup == "reused":
        verify(client, device.submission("CLM-1", nonce))
    else:
        clock.now += 301
    record = verify(client, device.submission(claim_id, nonce))
    assert record["reason"] == reason and not record["verified"] and not record["nonce_ok"]
    by_id = steps(record)
    assert by_id[failed_step]["status"] == "FAILED" and by_id[failed_step]["reason"] == reason
    if skipped_after:
        assert by_id[skipped_after]["status"] == "SKIPPED"
    assert by_id["SIGNATURE"]["status"] == "PASSED"  # independent of the nonce


def test_tampered_payload_fails_signature_step_with_hash_of_what_arrived(client, device):
    payload = device.submission("CLM-1", request_nonce(client))
    signed_hash = verify_digest(payload)
    payload["telemetry"]["device"]["model"] = "Test Devicf"
    payload["device"]["model"] = "Test Devicf"
    record = verify(client, payload)
    assert record["reason"] == "SIGNATURE_INVALID"
    assert record["integrity"]["payload_sha256"] != signed_hash  # h is computed server-side from what arrived
    assert steps(record)["SIGNATURE"]["status"] == "FAILED"
    assert steps(record)["TELEMETRY_BINDING"]["status"] == "PASSED"


def verify_digest(payload):
    from app.canonical import payload_digest

    return payload_digest(base64.b64decode(payload["keyframe_jpeg_b64"]), canonical_json(payload["telemetry"])).hex()


@pytest.mark.parametrize("field", ["device", "schema_version", "verdict"])
def test_unsigned_field_mismatch_names_the_field(client, device, field):
    payload = device.submission("CLM-1", request_nonce(client))
    payload[field] = {"model": "Spoofed"} if field == "device" else ("9.9.9" if field == "schema_version" else "RECAPTURE_SUSPECTED")
    record = verify(client, payload)
    assert record["reason"] == "TELEMETRY_MISMATCH" and record["signature_valid"]
    binding = steps(record)["TELEMETRY_BINDING"]
    assert binding["status"] == "FAILED" and field in binding["detail"]


def test_broken_chain_skips_dependent_steps(client, device):
    payload = device.submission("CLM-1", request_nonce(client))
    payload["attestation_cert_chain_b64"] = [device.chain_b64[0], device.chain_b64[0]]
    record = verify(client, payload)
    by_id = steps(record)
    assert by_id["CERT_CHAIN"]["status"] == "FAILED" and by_id["CERT_CHAIN"]["reason"] == "CERT_CHAIN_INVALID"
    assert by_id["SIGNATURE"]["status"] == "SKIPPED" and record["attestation_trust"] == "UNTRUSTED"


def test_demo_tamper_updates_the_integrity_record(client, device):
    record = verify(client, device.submission("CLM-1", request_nonce(client)))
    tampered = client.post(f"/api/v1/claims/{record['id']}/tamper").json()
    assert tampered["integrity"]["payload_sha256"] == tampered["payload_sha256"] != record["integrity"]["payload_sha256"]
    assert tampered["integrity"]["telemetry_sha256"] != record["integrity"]["telemetry_sha256"]
    assert tampered["integrity"]["jpeg_sha256"] == record["integrity"]["jpeg_sha256"]
    assert steps(tampered)["SIGNATURE"]["status"] == "FAILED"


def test_claim_stored_before_the_integrity_record_has_none(tmp_path, clock, device):
    with make_client(tmp_path, clock) as client:
        record = verify(client, device.submission("CLM-1", request_nonce(client)))
        with sqlite3.connect(tmp_path / "t.db") as db:
            db.execute("UPDATE claims SET integrity = NULL")
        old = client.get(f"/api/v1/claims/{record['id']}").json()
    assert old["integrity"] is None and old["attestation_trust"] is None and old["verified"] is True


def test_malformed_request_has_a_stable_reason(client, device):
    payload = device.submission("CLM-1", request_nonce(client))
    payload["verdict"] = "MAYBE"
    response = client.post(URL, json=payload)
    assert response.status_code == 422
    assert response.json()["reason"] == "MALFORMED_REQUEST" and isinstance(response.json()["detail"], list)


# --- abuse protection ---------------------------------------------------------------------------


def test_oversized_declared_body_is_rejected_with_413(tmp_path, clock):
    with make_client(tmp_path, clock, max_body_bytes=1000) as client:
        response = client.post(URL, content=b"x" * 1001, headers={"content-type": "application/json"})
        assert response.status_code == 413 and response.json()["reason"] == "REQUEST_TOO_LARGE"
        assert client.post("/api/v1/challenge", json={"claim_id": "CLM-1", "order_value_inr": 5}).status_code == 200


def test_oversized_chunked_body_is_rejected_with_413(tmp_path, clock):
    def chunks():
        for _ in range(5):
            yield b"x" * 300  # no Content-Length: size is only known while streaming

    with make_client(tmp_path, clock, max_body_bytes=1000) as client:
        response = client.post(URL, content=chunks(), headers={"content-type": "application/json"})
    assert response.status_code == 413 and response.json()["reason"] == "REQUEST_TOO_LARGE"


def test_max_size_keyframe_fits_the_default_body_limit(client, device):
    jpeg = b"\xff\xd8\xff" + b"\x00" * (8 * 1024 * 1024 - 3)
    assert verify(client, device.submission("CLM-1", request_nonce(client), jpeg=jpeg))["verified"]


def test_rate_limit_per_ip_with_sliding_window(tmp_path, clock):
    app = create_app(Settings(db_path=tmp_path / "r.db", rate_limit_requests=3, rate_limit_window_seconds=60, scrypt_n=2**4), clock)
    body = {"claim_id": "CLM-1", "order_value_inr": 5}
    with TestClient(app, client=("10.0.0.1", 1)) as first, TestClient(app, client=("10.0.0.2", 1)) as second:
        sign_in_as_admin(first)  # sign-in is a POST too, so it uses one of the three
        assert [first.post("/api/v1/challenge", json=body).status_code for _ in range(2)] == [200] * 2
        blocked = first.post("/api/v1/challenge", json=body)
        assert blocked.status_code == 429 and blocked.json()["reason"] == "RATE_LIMITED"
        assert int(blocked.headers["retry-after"]) >= 1
        assert first.get("/api/v1/claims").status_code == 200  # reads are not limited
        assert second.post("/api/v1/challenge", json=body).status_code == 200  # other client unaffected
        clock.now += 61
        assert first.post("/api/v1/challenge", json=body).status_code == 200


def test_rate_limit_can_be_disabled(tmp_path, clock):
    with make_client(tmp_path, clock, rate_limit_requests=0) as client:
        body = {"claim_id": "CLM-1", "order_value_inr": 5}
        assert all(client.post("/api/v1/challenge", json=body).status_code == 200 for _ in range(100))


def test_rejections_carry_cors_headers(tmp_path, clock):
    with TestClient(create_app(Settings(db_path=tmp_path / "t.db", max_body_bytes=10), clock)) as client:
        response = client.post(URL, content=b"x" * 50, headers={"origin": "http://localhost:3000"})
    assert response.status_code == 413
    assert response.headers["access-control-allow-origin"] == "http://localhost:3000"
