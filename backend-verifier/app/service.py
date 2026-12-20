"""Challenge issuance and claim verification."""

import base64
import hashlib
import json
import re
import secrets
import sqlite3
import uuid
from collections.abc import Callable

from app.attestation import HARDWARE_LEVELS, KeyAttestation, challenge_matches
from app.canonical import canonical_json, payload_digest
from app.config import Settings
from app.provenance import Chain, ChainError, parse_chain, signature_valid
from app.schemas import (
    AttestationTrust,
    ChallengeRequest,
    ChallengeResponse,
    ClaimRecord,
    EvidenceFrameInfo,
    IntegrityRecord,
    IntegrityStep,
    MAX_EVIDENCE_FRAMES,
    Reason,
    ReviewDecision,
    ReviewRecord,
    ReviewRequest,
    ReviewStatus,
    StepId,
    StepStatus,
    VerifyRequest,
    iso_utc,
)
from app.store import Frame, Store, dump_json
from app.trust import Anchor, AnchorResult, anchor_chain, load_roots


class ClaimNotFoundError(LookupError):
    pass


class TamperError(RuntimeError):
    pass


class VerifierService:
    def __init__(self, store: Store, settings: Settings, clock: Callable[[], float]) -> None:
        self._store = store
        self._ttl = settings.challenge_ttl_seconds
        self._clock = clock
        self._roots = load_roots(settings.attestation_roots_path)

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
        chain_error = ""
        try:
            chain = parse_chain(req.attestation_cert_chain_b64)
        except ChainError as exc:
            chain, chain_error = None, str(exc)
        sig_ok = chain is not None and signature_valid(chain.leaf, req.signature_b64, digest)
        attestation = chain.attestation if chain else None
        challenge_ok = None if attestation is None else challenge_matches(attestation.challenge, req.nonce)
        anchor = anchor_chain(chain.certs, self._roots, self._clock()) if chain else None
        mismatched = _telemetry_mismatches(req)
        evidence_step, evidence_frames = _evidence_frames(req)

        steps = [
            *_nonce_steps(nonce_reason),
            _step(StepId.CERT_CHAIN, chain is not None, Reason.CERT_CHAIN_INVALID, chain_error or None, skip=False),
            _anchor_step(anchor),
            _challenge_step(attestation, challenge_ok),
            _level_step(attestation),
            _step(
                StepId.SIGNATURE,
                sig_ok,
                Reason.SIGNATURE_INVALID,
                None if sig_ok else "signature does not verify over SHA-256(JPEG || canonical telemetry) with the leaf key",
                skip=chain is None,
            ),
            _step(
                StepId.TELEMETRY_BINDING,
                not mismatched,
                Reason.TELEMETRY_MISMATCH,
                None if not mismatched else "fields differ from the signed telemetry: " + ", ".join(mismatched),
                skip=False,
            ),
            evidence_step,
        ]
        trust = _attestation_trust(attestation, challenge_ok, anchor.status if anchor else None)
        integrity = IntegrityRecord(
            hash_algorithm="SHA-256(JPEG || canonical_json(telemetry))",
            payload_sha256=digest.hex(),
            jpeg_sha256=hashlib.sha256(req.keyframe_jpeg_b64).hexdigest(),
            telemetry_sha256=hashlib.sha256(telemetry_json).hexdigest(),
            attestation_trust=trust,
            steps=steps,
        )
        reason = next((step.reason for step in steps if step.status is StepStatus.FAILED and step.reason), Reason.OK)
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
                "capture_label": req.capture_label.value if sig_ok and not mismatched and req.capture_label else None,
                "integrity": integrity.model_dump_json(),
            },
            evidence_frames,
        )
        return self.get(row_id)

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
        fields: dict[str, object] = {
            "telemetry": bytes(telemetry),
            "payload_sha256": digest.hex(),
            "signature_valid": sig_ok,
            "reason": row["reason"] if sig_ok else Reason.SIGNATURE_INVALID.value,
            "tampered": True,
        }
        if row["integrity"]:
            integrity = IntegrityRecord.model_validate_json(row["integrity"])
            integrity.payload_sha256 = digest.hex()
            integrity.telemetry_sha256 = hashlib.sha256(telemetry).hexdigest()
            for step in integrity.steps:
                if step.id is StepId.SIGNATURE and not sig_ok:
                    step.status, step.reason = StepStatus.FAILED, Reason.SIGNATURE_INVALID
                    step.detail = "stored telemetry was altered after signing (demo tamper)"
            fields["integrity"] = integrity.model_dump_json()
        self._store.update_claim(row_id, **fields)
        return self.get(row_id)

    def _require(self, row_id: str) -> sqlite3.Row:
        row = self._store.get_claim(row_id)
        if row is None:
            raise ClaimNotFoundError(row_id)
        return row

    def get(self, row_id: str) -> ClaimRecord:
        row = self._require(row_id)
        latest = self._store.latest_reviews([row_id]).get(row_id)
        return _to_record(row, self._store.frame_infos([row_id]).get(row_id, []), latest)

    def list_claims(self, limit: int) -> list[ClaimRecord]:
        rows = self._store.list_claims(limit)
        ids = [row["id"] for row in rows]
        frames = self._store.frame_infos(ids) if rows else {}
        latest = self._store.latest_reviews(ids)
        return [_to_record(row, frames.get(row["id"], []), latest.get(row["id"])) for row in rows]

    def add_review(self, row_id: str, user_id: str, req: ReviewRequest) -> ReviewRecord:
        """Appends a human decision to the claim's audit trail; the verdict itself is never changed."""
        self._require(row_id)
        review_id = self._store.add_review(row_id, user_id, req.decision.value, req.note.strip(), self._clock())
        return next(r for r in self.reviews(row_id) if r.id == review_id)

    def reviews(self, row_id: str) -> list[ReviewRecord]:
        """Newest first."""
        self._require(row_id)
        return [_to_review(r) for r in self._store.list_reviews(row_id)]

    def image(self, row_id: str) -> bytes:
        return self._require(row_id)["keyframe"]

    def frame(self, row_id: str, n: int) -> bytes:
        self._require(row_id)
        jpeg = self._store.get_frame(row_id, n)
        if jpeg is None:
            raise ClaimNotFoundError(f"{row_id}/frames/{n}")
        return jpeg


def _telemetry_mismatches(req: VerifyRequest) -> list[str]:
    """Names of unsigned top-level fields (stored or shown) that differ from what the device signed."""
    expected = {
        "schema_version": req.schema_version,
        "claim_id": req.claim_id,
        "nonce": req.nonce,
        "verdict": req.verdict.value,
        "signals": req.signals,
        "device": req.device,
    }
    mismatched = [key for key, value in expected.items() if req.telemetry.get(key) != value]
    # The optional label is shown to merchants as a tag, so it must be the signed one: absent on both sides, or equal.
    label = req.capture_label.value if req.capture_label else None
    if req.telemetry.get("capture_label") != label or ("capture_label" in req.telemetry) != (label is not None):
        mismatched.append("capture_label")
    return mismatched


_SHA256_HEX = re.compile(r"^[0-9a-f]{64}$")


def _evidence_frames(req: VerifyRequest) -> tuple[IntegrityStep, list[Frame]]:
    """Checks the extra frames' bytes against the hashes and offsets the device signed in telemetry.evidence_frames.

    Returns the frames to store, which is empty unless every frame matched. A frame is never shown to a merchant
    unless its bytes are the ones that were signed.
    """
    step_id = StepId.EVIDENCE_FRAMES
    uploaded = req.evidence_frames_jpeg_b64 or []
    if "evidence_frames" not in req.telemetry and not uploaded:
        return IntegrityStep(id=step_id, status=StepStatus.SKIPPED, detail="no additional evidence frames"), []

    def failed(detail: str) -> tuple[IntegrityStep, list[Frame]]:
        return IntegrityStep(id=step_id, status=StepStatus.FAILED, reason=Reason.TELEMETRY_MISMATCH, detail=detail), []

    signed = req.telemetry.get("evidence_frames")
    if not isinstance(signed, list) or not 1 <= len(signed) <= MAX_EVIDENCE_FRAMES:
        return failed(f"telemetry.evidence_frames must be a list of 1 to {MAX_EVIDENCE_FRAMES} entries")
    refs: list[tuple[str, int]] = []
    for entry in signed:
        ok = isinstance(entry, dict) and set(entry) == {"sha256", "offset_ms"}
        sha, offset = (entry["sha256"], entry["offset_ms"]) if ok else (None, None)
        if not (isinstance(sha, str) and _SHA256_HEX.match(sha) and isinstance(offset, int) and not isinstance(offset, bool) and offset >= 0):
            return failed("each signed evidence frame needs a lowercase hex sha256 and a non-negative integer offset_ms")
        refs.append((sha, offset))
    if len(refs) != len(uploaded):
        return failed(f"{len(refs)} evidence frames were signed but {len(uploaded)} were uploaded")
    digests = [hashlib.sha256(jpeg).hexdigest() for jpeg in uploaded]
    wrong = [str(n) for n, (digest, (sha, _)) in enumerate(zip(digests, refs, strict=True), start=1) if digest != sha]
    if wrong:
        return failed("uploaded bytes differ from the signed hash for evidence frame " + ", ".join(wrong))
    frames = [Frame(jpeg, sha, offset) for jpeg, (sha, offset) in zip(uploaded, refs, strict=True)]
    return IntegrityStep(id=step_id, status=StepStatus.PASSED, detail=f"{len(frames)} frames match the signed hashes"), frames


_NONCE_ORDER = (
    (StepId.NONCE_ISSUED, Reason.NONCE_UNKNOWN, "no challenge was issued for this nonce"),
    (StepId.NONCE_CLAIM_BOUND, Reason.NONCE_CLAIM_MISMATCH, "the nonce was issued for a different claim_id"),
    (StepId.NONCE_UNUSED, Reason.NONCE_REUSED, "the nonce was already consumed by an earlier submission"),
    (StepId.NONCE_FRESH, Reason.NONCE_EXPIRED, "the nonce expired before submission"),
)


def _nonce_steps(nonce_reason: Reason) -> list[IntegrityStep]:
    """Nonce checks run in order and stop at the first failure; later ones are SKIPPED."""
    steps: list[IntegrityStep] = []
    failed = False
    for step_id, reason, detail in _NONCE_ORDER:
        if failed:
            steps.append(IntegrityStep(id=step_id, status=StepStatus.SKIPPED))
        elif reason is nonce_reason:
            failed = True
            steps.append(IntegrityStep(id=step_id, status=StepStatus.FAILED, reason=reason, detail=detail))
        else:
            steps.append(IntegrityStep(id=step_id, status=StepStatus.PASSED))
    return steps


def _step(step_id: StepId, ok: bool, reason: Reason, detail: str | None, *, skip: bool) -> IntegrityStep:
    if skip:
        return IntegrityStep(id=step_id, status=StepStatus.SKIPPED, detail="certificate chain unusable")
    if ok:
        return IntegrityStep(id=step_id, status=StepStatus.PASSED)
    return IntegrityStep(id=step_id, status=StepStatus.FAILED, reason=reason, detail=detail)


def _anchor_step(anchor: AnchorResult | None) -> IntegrityStep:
    step_id = StepId.ATTESTATION_ANCHOR
    if anchor is None:
        return IntegrityStep(id=step_id, status=StepStatus.SKIPPED, detail="certificate chain unusable")
    if anchor.status is Anchor.UNANCHORED:
        return IntegrityStep(id=step_id, status=StepStatus.SKIPPED, detail=anchor.detail)
    if anchor.status is Anchor.ANCHORED:
        return IntegrityStep(id=step_id, status=StepStatus.PASSED, detail=anchor.detail)
    return IntegrityStep(id=step_id, status=StepStatus.FAILED, reason=Reason.CERT_CHAIN_INVALID, detail=anchor.detail)


def _challenge_step(attestation: KeyAttestation | None, challenge_ok: bool | None) -> IntegrityStep:
    step_id = StepId.ATTESTATION_CHALLENGE
    if attestation is None:
        return IntegrityStep(id=step_id, status=StepStatus.SKIPPED, detail="no attestation extension in the leaf")
    if challenge_ok:
        return IntegrityStep(id=step_id, status=StepStatus.PASSED)
    return IntegrityStep(
        id=step_id,
        status=StepStatus.FAILED,
        reason=Reason.ATTESTATION_CHALLENGE_MISMATCH,
        detail="attestation challenge differs from the issued nonce",
    )


def _level_step(attestation: KeyAttestation | None) -> IntegrityStep:
    step_id = StepId.ATTESTATION_SECURITY_LEVEL
    if attestation is None:
        return IntegrityStep(id=step_id, status=StepStatus.SKIPPED, detail="no attestation extension in the leaf")
    if attestation.security_level in HARDWARE_LEVELS:
        return IntegrityStep(id=step_id, status=StepStatus.PASSED, detail=attestation.security_level)
    return IntegrityStep(
        id=step_id, status=StepStatus.WARNING, detail=f"key is not hardware-backed ({attestation.security_level})"
    )


def _attestation_trust(
    attestation: KeyAttestation | None, challenge_ok: bool | None, anchor: Anchor | None
) -> AttestationTrust:
    if anchor is None or anchor is Anchor.UNTRUSTED or challenge_ok is False:
        return AttestationTrust.UNTRUSTED
    if attestation is None:
        return AttestationTrust.ABSENT
    if attestation.security_level not in HARDWARE_LEVELS:
        return AttestationTrust.SOFTWARE_ONLY
    return AttestationTrust.TRUSTED if anchor is Anchor.ANCHORED else AttestationTrust.UNANCHORED


_IN_REVIEW = {ReviewDecision.STANDARD_REVIEW, ReviewDecision.ESCALATE}


def _to_review(row: sqlite3.Row) -> ReviewRecord:
    return ReviewRecord(
        id=row["id"],
        claim_row_id=row["claim_row_id"],
        decision=row["decision"],
        note=row["note"],
        reviewer_id=row["user_id"],
        reviewer_name=row["reviewer_name"] or "Removed user",
        created_at_utc=iso_utc(row["created_at"]),
    )


def _to_record(row: sqlite3.Row, frames: list[sqlite3.Row], latest_review: sqlite3.Row | None) -> ClaimRecord:
    level = row["attestation_security_level"]
    match = row["attestation_challenge_match"]
    integrity = IntegrityRecord.model_validate_json(row["integrity"]) if row["integrity"] else None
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
        attestation_trust=integrity.attestation_trust if integrity else None,
        integrity=integrity,
        evidence_frames=[
            EvidenceFrameInfo(
                index=f["n"],
                url=f"/api/v1/claims/{row['id']}/frames/{f['n']}",
                sha256=f["sha256"],
                offset_ms=f["offset_ms"],
                size_bytes=f["size_bytes"],
            )
            for f in frames
        ]
        or None,
        review_status=_review_status(latest_review),
        latest_review=None if latest_review is None else _to_review(latest_review),
    )


def _review_status(latest: sqlite3.Row | None) -> ReviewStatus:
    if latest is None:
        return ReviewStatus.NEW
    return ReviewStatus.IN_REVIEW if ReviewDecision(latest["decision"]) in _IN_REVIEW else ReviewStatus.DECIDED
