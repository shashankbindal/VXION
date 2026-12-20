"""Public API models."""

from collections.abc import Callable
from datetime import UTC, datetime
from enum import StrEnum
from typing import Annotated, Any, Literal

from pydantic import AfterValidator, Base64Bytes, BaseModel, ConfigDict, Field

MAX_KEYFRAME_BYTES = 8 * 1024 * 1024
# Additional evidence frames from the same sweep: the app sends at most 3 JPEGs of the 480x640 analysis frame (about
# 50-150 KB each), so 512 KiB per frame is generous and the whole set stays under 1.5 MiB, well inside max_body_bytes.
MAX_EVIDENCE_FRAMES = 3
MAX_EVIDENCE_FRAME_BYTES = 512 * 1024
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


class StepId(StrEnum):
    """Verification steps in the order they are evaluated; the first failed step decides `reason`."""

    NONCE_ISSUED = "NONCE_ISSUED"
    NONCE_CLAIM_BOUND = "NONCE_CLAIM_BOUND"
    NONCE_UNUSED = "NONCE_UNUSED"
    NONCE_FRESH = "NONCE_FRESH"
    CERT_CHAIN = "CERT_CHAIN"
    ATTESTATION_ANCHOR = "ATTESTATION_ANCHOR"
    ATTESTATION_CHALLENGE = "ATTESTATION_CHALLENGE"
    ATTESTATION_SECURITY_LEVEL = "ATTESTATION_SECURITY_LEVEL"
    SIGNATURE = "SIGNATURE"
    TELEMETRY_BINDING = "TELEMETRY_BINDING"
    EVIDENCE_FRAMES = "EVIDENCE_FRAMES"


class StepStatus(StrEnum):
    PASSED = "PASSED"
    FAILED = "FAILED"
    WARNING = "WARNING"  # informational; does not change `reason` or `verified`
    SKIPPED = "SKIPPED"  # not applicable, or an earlier step made it meaningless


class AttestationTrust(StrEnum):
    """How far the Key Attestation can be believed. Only TRUSTED means anchored to a configured Google root."""

    TRUSTED = "TRUSTED"  # chain anchored to a configured root, challenge matches, hardware-backed key
    UNANCHORED = "UNANCHORED"  # attestation present and consistent, but no roots are configured to anchor it
    SOFTWARE_ONLY = "SOFTWARE_ONLY"  # attestation present but the key is software-backed
    UNTRUSTED = "UNTRUSTED"  # unusable chain, not anchored to the configured roots, or wrong challenge
    ABSENT = "ABSENT"  # no attestation extension in the leaf certificate


def _jpeg_checker(label: str, limit: int) -> Callable[[bytes], bytes]:
    def check(data: bytes) -> bytes:
        if not data.startswith(_JPEG_MAGIC):
            raise ValueError(f"{label} is not a JPEG")
        if len(data) > limit:
            raise ValueError(f"{label} exceeds size limit")
        return data

    return check


ClaimId = Annotated[str, Field(min_length=1, max_length=64, pattern=r"^[A-Za-z0-9_-]+$")]
JpegBytes = Annotated[Base64Bytes, AfterValidator(_jpeg_checker("keyframe_jpeg_b64", MAX_KEYFRAME_BYTES))]
EvidenceJpegBytes = Annotated[
    Base64Bytes, AfterValidator(_jpeg_checker("evidence_frames_jpeg_b64 item", MAX_EVIDENCE_FRAME_BYTES))
]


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
    evidence_frames_jpeg_b64: list[EvidenceJpegBytes] | None = Field(
        default=None,
        max_length=MAX_EVIDENCE_FRAMES,
        description="Optional extra frames from the same sweep. When present, telemetry.evidence_frames (signed) must "
        "list the SHA-256 and time offset of each, in the same order; when absent the telemetry must not carry it.",
    )


class IntegrityStep(BaseModel):
    id: StepId
    status: StepStatus
    reason: Reason | None = Field(default=None, description="The `reason` this step produces when FAILED.")
    detail: str | None = None


class IntegrityRecord(BaseModel):
    """Evidence-integrity record: what was hashed and which checks passed, in evaluation order."""

    hash_algorithm: str
    payload_sha256: str = Field(description="h: the digest the device signed.")
    jpeg_sha256: str
    telemetry_sha256: str
    attestation_trust: AttestationTrust
    steps: list[IntegrityStep]


class EvidenceFrameInfo(BaseModel):
    """One stored extra evidence frame; only frames whose bytes matched the signed hashes are ever listed."""

    index: int = Field(ge=1, le=MAX_EVIDENCE_FRAMES, description="1-based; the keyframe is the unnumbered first frame.")
    url: str
    sha256: str = Field(description="Hex SHA-256 of the stored JPEG, as signed in telemetry.evidence_frames.")
    offset_ms: int = Field(ge=0, description="Signed time of the frame after the keyframe.")
    size_bytes: int


class ErrorBody(BaseModel):
    """Body of 413 and 429 rejections and of 422 (alongside FastAPI's `detail` list)."""

    detail: Any
    reason: Literal["MALFORMED_REQUEST", "REQUEST_TOO_LARGE", "RATE_LIMITED"]


class AuthErrorBody(BaseModel):
    """Body of authentication, authorisation, CSRF and login-throttle rejections."""

    detail: str
    reason: Literal["NOT_AUTHENTICATED", "FORBIDDEN", "CSRF_REJECTED", "INVALID_CREDENTIALS", "RATE_LIMITED", "CONFLICT"]


class Role(StrEnum):
    ADMIN = "admin"
    REVIEWER = "reviewer"


EMAIL_PATTERN = r"^[^@\s]{1,64}@[^@\s]{1,255}\.[^@\s.]{2,}$"
PASSWORD_MIN_LENGTH = 10
MAX_PASSWORD_LENGTH = 256  # bounds scrypt work per request
MAX_NOTE_LENGTH = 500


class LoginRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    email: str = Field(max_length=320)
    password: str = Field(max_length=MAX_PASSWORD_LENGTH)


class DemoLogin(BaseModel):
    email: str
    password: str
    note: str


class UserRecord(BaseModel):
    id: str
    email: str
    display_name: str
    role: Role
    active: bool
    created_at_utc: str


class CreateUserRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    email: str = Field(pattern=EMAIL_PATTERN)
    display_name: str = Field(min_length=1, max_length=80)
    role: Role
    password: str = Field(min_length=PASSWORD_MIN_LENGTH, max_length=MAX_PASSWORD_LENGTH, description="Temporary password.")


class UpdateUserRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    active: bool | None = Field(default=None, description="false deactivates the user and ends their sessions.")
    password: str | None = Field(
        default=None, min_length=PASSWORD_MIN_LENGTH, max_length=MAX_PASSWORD_LENGTH, description="Reset the password; ends the user's sessions."
    )


class ReviewDecision(StrEnum):
    """What the human reviewer chose to do next. Never a statement that a claim is genuine or fraudulent."""

    PROCEED_ORDINARY_CHECKS = "PROCEED_ORDINARY_CHECKS"
    REQUEST_RETRY = "REQUEST_RETRY"
    STANDARD_REVIEW = "STANDARD_REVIEW"
    ESCALATE = "ESCALATE"


class ReviewStatus(StrEnum):
    NEW = "NEW"
    IN_REVIEW = "IN_REVIEW"
    DECIDED = "DECIDED"


class ReviewRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    decision: ReviewDecision
    note: str = Field(default="", max_length=MAX_NOTE_LENGTH)


class ReviewRecord(BaseModel):
    id: int
    claim_row_id: str
    decision: ReviewDecision
    note: str
    reviewer_id: str
    reviewer_name: str
    created_at_utc: str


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
    attestation_trust: AttestationTrust | None = Field(
        default=None, description="Mirror of integrity.attestation_trust; null for claims stored before it existed."
    )
    integrity: IntegrityRecord | None = Field(
        default=None, description="Null for claims stored before the integrity record existed."
    )
    evidence_frames: list[EvidenceFrameInfo] | None = Field(
        default=None, description="Extra frames from the same sweep; null when there are none (or the check failed)."
    )
    review_status: ReviewStatus = Field(
        default=ReviewStatus.NEW,
        description="Derived from the latest review: NEW (none), IN_REVIEW (STANDARD_REVIEW or ESCALATE), "
        "DECIDED (PROCEED_ORDINARY_CHECKS or REQUEST_RETRY).",
    )
    latest_review: ReviewRecord | None = None


def iso_utc(epoch: float) -> str:
    return datetime.fromtimestamp(epoch, UTC).strftime("%Y-%m-%dT%H:%M:%SZ")
