"""Extra evidence frames: bound to the signed telemetry by SHA-256, stored, served and reported in the integrity record."""

import base64
import hashlib
import os

import pytest

from app.schemas import MAX_EVIDENCE_FRAME_BYTES
from tests.conftest import request_nonce
from tests.test_verify import post_verify

FRAMES = [(b"\xff\xd8\xff\xe0" + os.urandom(64) + b"\xff\xd9", offset) for offset in (900, 1800, 2700)]


def step(record, step_id):
    return next(s for s in record["integrity"]["steps"] if s["id"] == step_id)


def submit(client, device, frames):
    return post_verify(client, device.submission("CLM-1", request_nonce(client), evidence_frames=frames))


def test_matching_frames_are_stored_served_and_listed(client, device):
    record = submit(client, device, FRAMES)
    assert record["verified"] and record["reason"] == "OK"
    assert step(record, "EVIDENCE_FRAMES")["status"] == "PASSED"
    assert [(f["index"], f["offset_ms"], f["size_bytes"]) for f in record["evidence_frames"]] == [
        (n, offset, len(data)) for n, (data, offset) in enumerate(FRAMES, start=1)
    ]
    for info, (data, _) in zip(record["evidence_frames"], FRAMES, strict=True):
        assert info["sha256"] == hashlib.sha256(data).hexdigest()
        served = client.get(info["url"])
        assert served.content == data and served.headers["content-type"] == "image/jpeg"
    assert client.get(f"/api/v1/claims/{record['id']}").json()["evidence_frames"] == record["evidence_frames"]
    assert client.get("/api/v1/claims").json()[0]["evidence_frames"] == record["evidence_frames"]


def test_claim_without_frames_is_unchanged(client, device):
    record = post_verify(client, device.submission("CLM-1", request_nonce(client)))
    assert record["evidence_frames"] is None
    assert step(record, "EVIDENCE_FRAMES")["status"] == "SKIPPED"
    assert client.get(f"/api/v1/claims/{record['id']}/frames/1").status_code == 404


def test_swapped_frame_bytes_fail_with_telemetry_mismatch_and_are_not_stored(client, device):
    body = device.submission("CLM-1", request_nonce(client), evidence_frames=FRAMES)
    body["evidence_frames_jpeg_b64"][1] = base64.b64encode(b"\xff\xd8\xff\xe0" + b"forged" + b"\xff\xd9").decode()
    record = post_verify(client, body)
    assert not record["verified"] and record["reason"] == "TELEMETRY_MISMATCH"
    assert record["signature_valid"] is True
    failed = step(record, "EVIDENCE_FRAMES")
    assert failed["status"] == "FAILED" and failed["reason"] == "TELEMETRY_MISMATCH" and "frame 2" in failed["detail"]
    assert record["evidence_frames"] is None
    assert client.get(f"/api/v1/claims/{record['id']}/frames/1").status_code == 404


def test_unsigned_frames_are_rejected(client, device):
    body = device.submission("CLM-1", request_nonce(client))
    body["evidence_frames_jpeg_b64"] = [base64.b64encode(FRAMES[0][0]).decode()]
    record = post_verify(client, body)
    assert record["reason"] == "TELEMETRY_MISMATCH" and step(record, "EVIDENCE_FRAMES")["status"] == "FAILED"


def test_signed_hashes_without_uploaded_frames_are_rejected(client, device):
    body = device.submission("CLM-1", request_nonce(client), evidence_frames=FRAMES)
    del body["evidence_frames_jpeg_b64"]
    record = post_verify(client, body)
    assert record["reason"] == "TELEMETRY_MISMATCH" and "3 evidence frames were signed" in step(record, "EVIDENCE_FRAMES")["detail"]


def test_fewer_uploaded_than_signed_is_rejected(client, device):
    body = device.submission("CLM-1", request_nonce(client), evidence_frames=FRAMES)
    body["evidence_frames_jpeg_b64"].pop()
    assert post_verify(client, body)["reason"] == "TELEMETRY_MISMATCH"


@pytest.mark.parametrize(
    "entries",
    [
        [],
        "x",
        [{"sha256": "AB" * 32, "offset_ms": 1}],
        [{"sha256": "ab" * 32, "offset_ms": -1}],
        [{"sha256": "ab" * 32, "offset_ms": 1.5}],
        [{"sha256": "ab" * 32, "offset_ms": True}],
        [{"sha256": "ab" * 32, "offset_ms": 1, "extra": 0}],
        [{"sha256": "ab" * 32, "offset_ms": 1}] * 4,
    ],
)
def test_malformed_signed_entries_fail(client, device, entries):
    # Sign the malformed entries as they are: the backend must reject them rather than trust the signature alone.
    body = device.submission("CLM-1", request_nonce(client), evidence_frames=[])
    body["telemetry"]["evidence_frames"] = entries
    from cryptography.hazmat.primitives import hashes
    from cryptography.hazmat.primitives.asymmetric import ec

    from app.canonical import canonical_json, payload_digest

    digest = payload_digest(base64.b64decode(body["keyframe_jpeg_b64"]), canonical_json(body["telemetry"]))
    body["signature_b64"] = base64.b64encode(device.key.sign(digest, ec.ECDSA(hashes.SHA256()))).decode()
    del body["evidence_frames_jpeg_b64"]
    record = post_verify(client, body)
    assert record["signature_valid"] and record["reason"] == "TELEMETRY_MISMATCH"
    assert step(record, "EVIDENCE_FRAMES")["status"] == "FAILED"


def test_oversized_or_non_jpeg_or_too_many_frames_are_malformed_requests(client, device):
    def post(frames_b64):
        body = device.submission("CLM-1", request_nonce(client), evidence_frames=FRAMES[:1])
        body["evidence_frames_jpeg_b64"] = frames_b64
        return client.post("/api/v1/verify", json=body)

    huge = b"\xff\xd8\xff" + b"0" * MAX_EVIDENCE_FRAME_BYTES
    for bad in ([huge], [b"not a jpeg"], [FRAMES[0][0]] * 4):
        response = post([base64.b64encode(b).decode() for b in bad])
        assert response.status_code == 422 and response.json()["reason"] == "MALFORMED_REQUEST"


def test_frame_endpoint_rejects_out_of_range_and_unknown_claims(client, device):
    record = submit(client, device, FRAMES[:1])
    assert client.get(f"/api/v1/claims/{record['id']}/frames/1").status_code == 200
    assert client.get(f"/api/v1/claims/{record['id']}/frames/2").status_code == 404
    assert client.get(f"/api/v1/claims/{record['id']}/frames/0").status_code == 422
    assert client.get(f"/api/v1/claims/{record['id']}/frames/4").status_code == 422
    assert client.get("/api/v1/claims/nope/frames/1").status_code == 404


def test_old_database_without_the_frames_table_is_upgraded(tmp_path):
    import sqlite3

    from app.store import Store

    path = tmp_path / "old.db"
    db = sqlite3.connect(path)
    db.execute("CREATE TABLE claims (id TEXT PRIMARY KEY)")
    db.commit()
    db.close()
    Store(path)  # must not raise; claim_frames is created with IF NOT EXISTS
    db = sqlite3.connect(path)
    assert db.execute("SELECT name FROM sqlite_master WHERE name = 'claim_frames'").fetchone()
    db.close()
