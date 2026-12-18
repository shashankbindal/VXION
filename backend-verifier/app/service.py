"""Challenge issuance and claim verification."""

import base64
import json
import secrets
import sqlite3
import uuid
from collections.abc import Callable

from app.attestation import challenge_matches
from app.canonical import canonical_json, payload_digest
from app.config import Settings
from app.provenance import Chain, ChainError, parse_chain, signature_valid
from app.schemas import (
    ChallengeRequest,
    ChallengeResponse,
    ClaimRecord,
    Reason,
    VerifyRequest,
    iso_utc,
)
from app.store import Store, dump_json


class ClaimNotFoundError(LookupError):
    pass


class TamperError(RuntimeError):
    pass


class VerifierService:
    def __init__(self, store: Store, settings: Settings, clock: Callable[[], float]) -> None:
        self._store = store
        self._ttl = settings.challenge_ttl_seconds
        self._clock = clock

    def issue_challenge(self, req: ChallengeRequest) -> ChallengeResponse:
        nonce = secrets.token_hex(32)
        expires_at = self._clock() + self._ttl
        self._store.add_challenge(nonce, req.claim_id, req.order_value_inr, expires_at)
        return ChallengeResponse(claim_id=req.claim_id, nonce=nonce, expires_at_utc=iso_utc(expires_at))

    def _check_nonce(self, nonce: str, claim_id: str) -> Reason:
        """Validate and consume the nonce; consumption is atomic."""
        now = self._clock()
        challenge = self._store.get_challenge(nonce)
        if challenge is None:
            return Reason.NONCE_UNKNOWN
        if challenge.claim_id != claim_id:
            return Reason.NONCE_CLAIM_MISMATCH
        if challenge.used:
            return Reason.NONCE_REUSED
        if now >= challenge.expires_at:
            return Reason.NONCE_EXPIRED
        if not self._store.consume_challenge(nonce, claim_id, now):
            return Reason.NONCE_REUSED
        return Reason.OK

    def verify(self, req: VerifyRequest) -> ClaimRecord:
        telemetry_json = canonical_json(req.telemetry)
        digest = payload_digest(req.keyframe_jpeg_b64, telemetry_json)

        nonce_reason = self._check_nonce(req.nonce, req.claim_id)
        chain: Chain | None
        try:
            chain = parse_chain(req.attestation_cert_chain_b64)
        except ChainError:
            chain = None
        sig_ok = chain is not None and signature_valid(chain.leaf, req.signature_b64, digest)
        attestation = chain.attestation if chain else None
        challenge_ok = None if attestation is None else challenge_matches(attestation.challenge, req.nonce)

        telemetry_ok = _telemetry_consistent(req)
        reason = self._first_failure(
            nonce_reason=nonce_reason,
            chain_ok=chain is not None,
            challenge_ok=challenge_ok,
            sig_ok=sig_ok,
            telemetry_ok=telemetry_ok,
        )
        row_id = uuid.uuid4().hex
        self._store.add_claim(
            {
                "id": row_id,
                "claim_id": req.claim_id,
                "nonce": req.nonce,
                "schema_version": req.schema_version,
                "verdict": req.verdict.value,
                "signals": dump_json(req.signals),
                "device": dump_json(req.device),
                "received_at": self._clock(),
                "nonce_ok": nonce_reason is Reason.OK,
                "signature_valid": sig_ok,
                "reason": reason.value,
                "attestation_security_level": attestation.security_level if attestation else None,
                "attestation_challenge_match": challenge_ok,
                "payload_sha256": digest.hex(),
                "keyframe": req.keyframe_jpeg_b64,
                "telemetry": telemetry_json,
                "signature": req.signature_b64,
                "cert_chain": dump_json([base64.b64encode(c).decode() for c in req.attestation_cert_chain_b64]),
                "capture_label": req.capture_label.value if sig_ok and telemetry_ok and req.capture_label else None,
            }
        )
        return self.get(row_id)

    @staticmethod
    def _first_failure(
        *, nonce_reason: Reason, chain_ok: bool, challenge_ok: bool | None, sig_ok: bool, telemetry_ok: bool
    ) -> Reason:
        if nonce_reason is not Reason.OK:
            return nonce_reason
        if not chain_ok:
            return Reason.CERT_CHAIN_INVALID
        if challenge_ok is False:
            return Reason.ATTESTATION_CHALLENGE_MISMATCH
        if not sig_ok:
            return Reason.SIGNATURE_INVALID
        if not telemetry_ok:
            return Reason.TELEMETRY_MISMATCH
        return Reason.OK

    def tamper(self, row_id: str) -> ClaimRecord:
        """DEMO ONLY: flip one stored telemetry byte, then re-verify the signature."""
        row = self._require(row_id)
        if row["tampered"]:
            raise TamperError("claim already tampered")
        telemetry = bytearray(row["telemetry"])
        telemetry[len(telemetry) // 2] ^= 0x01
        digest = payload_digest(row["keyframe"], bytes(telemetry))
        chain = parse_chain([base64.b64decode(c) for c in json.loads(row["cert_chain"])])
        sig_ok = signature_valid(chain.leaf, row["signature"], digest)
        self._store.update_claim(
            row_id,
            telemetry=bytes(telemetry),
            payload_sha256=digest.hex(),
            signature_valid=sig_ok,
            reason=row["reason"] if sig_ok else Reason.SIGNATURE_INVALID.value,
            tampered=True,
        )
        return self.get(row_id)

    def _require(self, row_id: str) -> sqlite3.Row:
        row = self._store.get_claim(row_id)
        if row is None:
            raise ClaimNotFoundError(row_id)
        return row

    def get(self, row_id: str) -> ClaimRecord:
        return _to_record(self._require(row_id))

    def list_claims(self, limit: int) -> list[ClaimRecord]:
        return [_to_record(row) for row in self._store.list_claims(limit)]

    def image(self, row_id: str) -> bytes:
        return self._require(row_id)["keyframe"]


def _telemetry_consistent(req: VerifyRequest) -> bool:
    """Every unsigned top-level field that is stored or shown must equal what the device signed."""
    expected = {
        "schema_version": req.schema_version,
        "claim_id": req.claim_id,
        "nonce": req.nonce,
        "verdict": req.verdict.value,
        "signals": req.signals,
        "device": req.device,
    }
    # The optional label is shown to merchants as a tag, so it must be the signed one: absent on both sides, or equal.
    label = req.capture_label.value if req.capture_label else None
    if req.telemetry.get("capture_label") != label or ("capture_label" in req.telemetry) != (label is not None):
        return False
    return all(req.telemetry.get(key) == value for key, value in expected.items())


def _to_record(row: sqlite3.Row) -> ClaimRecord:
    level = row["attestation_security_level"]
    match = row["attestation_challenge_match"]
    return ClaimRecord(
        id=row["id"],
        claim_id=row["claim_id"],
        nonce=row["nonce"],
        schema_version=row["schema_version"],
        verdict=row["verdict"],
        signals=json.loads(row["signals"]),
        device=json.loads(row["device"]),
        received_at_utc=iso_utc(row["received_at"]),
        nonce_ok=bool(row["nonce_ok"]),
        signature_valid=bool(row["signature_valid"]),
        verified=row["reason"] == Reason.OK.value,
        reason=row["reason"],
        attestation="absent" if level is None else "present",
        attestation_security_level=level,
        attestation_challenge_match=None if match is None else bool(match),
        payload_sha256=row["payload_sha256"],
        tampered=bool(row["tampered"]),
        image_url=f"/api/v1/claims/{row['id']}/image",
        capture_label=row["capture_label"] if row["signature_valid"] and row["reason"] != Reason.TELEMETRY_MISMATCH.value else None,
    )
