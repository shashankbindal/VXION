"""Public API models."""

from datetime import UTC, datetime
from enum import StrEnum
from typing import Annotated, Any, Literal

from pydantic import AfterValidator, Base64Bytes, BaseModel, ConfigDict, Field

MAX_KEYFRAME_BYTES = 8 * 1024 * 1024
_JPEG_MAGIC = b"\xff\xd8\xff"


class Verdict(StrEnum):
    CAPTURE_CHECKS_PASSED = "CAPTURE_CHECKS_PASSED"
    RECAPTURE_SUSPECTED = "RECAPTURE_SUSPECTED"
    INSUFFICIENT_EVIDENCE = "INSUFFICIENT_EVIDENCE"
    ACCESSIBLE_FALLBACK = "ACCESSIBLE_FALLBACK"


class CaptureLabel(StrEnum):
    """Developer-mode ground truth signed into the telemetry by debug builds; absent in the normal flow."""

    REAL = "real"
    SCREEN_REPLAY = "screen_replay"
    PRINT_REPLAY = "print_replay"
    FLAT_LEGIT = "flat_legit"
    UNLABELED = "unlabeled"


class Reason(StrEnum):
    OK = "OK"
    NONCE_UNKNOWN = "NONCE_UNKNOWN"
    NONCE_CLAIM_MISMATCH = "NONCE_CLAIM_MISMATCH"
    NONCE_EXPIRED = "NONCE_EXPIRED"
    NONCE_REUSED = "NONCE_REUSED"
    CERT_CHAIN_INVALID = "CERT_CHAIN_INVALID"
    ATTESTATION_CHALLENGE_MISMATCH = "ATTESTATION_CHALLENGE_MISMATCH"
    SIGNATURE_INVALID = "SIGNATURE_INVALID"
    TELEMETRY_MISMATCH = "TELEMETRY_MISMATCH"


def _check_jpeg(data: bytes) -> bytes:
    if not data.startswith(_JPEG_MAGIC):
        raise ValueError("keyframe_jpeg_b64 is not a JPEG")
    if len(data) > MAX_KEYFRAME_BYTES:
        raise ValueError("keyframe exceeds size limit")
    return data


ClaimId = Annotated[str, Field(min_length=1, max_length=64, pattern=r"^[A-Za-z0-9_-]+$")]
JpegBytes = Annotated[Base64Bytes, AfterValidator(_check_jpeg)]


class ChallengeRequest(BaseModel):
    claim_id: ClaimId
    order_value_inr: int = Field(gt=0)


class ChallengeResponse(BaseModel):
    claim_id: str
    nonce: str
    expires_at_utc: str


class VerifyRequest(BaseModel):
    """Signed payload: h = SHA-256(JPEG || canonical_json(telemetry))."""

    model_config = ConfigDict(extra="forbid")

    schema_version: str
    claim_id: ClaimId
    nonce: str = Field(pattern=r"^[0-9a-f]{64}$")
    verdict: Verdict
    signals: dict[str, Any]
    device: dict[str, Any]
    telemetry: dict[str, Any]
    keyframe_jpeg_b64: JpegBytes
    signature_b64: Base64Bytes
    attestation_cert_chain_b64: list[Base64Bytes] = Field(min_length=1, max_length=10)
    capture_label: CaptureLabel | None = Field(
        default=None,
        description="Developer-mode ground-truth label. When present it must equal telemetry.capture_label "
        "(signed); when absent the telemetry must not carry one.",
    )


class ClaimRecord(BaseModel):
    id: str
    claim_id: str
    nonce: str
    schema_version: str
    verdict: Verdict
    signals: dict[str, Any]
    device: dict[str, Any]
    received_at_utc: str
    nonce_ok: bool
    signature_valid: bool
    verified: bool
    reason: Reason
    attestation: Literal["present", "absent"]
    attestation_security_level: str | None
    attestation_challenge_match: bool | None
    payload_sha256: str
    tampered: bool
    image_url: str
    capture_label: CaptureLabel | None = Field(
        default=None, description="Developer-mode label authenticated by the telemetry signature, when available."
    )


def iso_utc(epoch: float) -> str:
    return datetime.fromtimestamp(epoch, UTC).strftime("%Y-%m-%dT%H:%M:%SZ")
