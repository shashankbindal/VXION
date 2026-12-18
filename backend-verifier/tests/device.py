"""Test-side simulation of the Android device: real P-256 keys, certs and signing."""

import base64
import datetime as dt
import hashlib
import os
from dataclasses import dataclass, field
from typing import Any

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID

from app.attestation import ATTESTATION_OID
from app.canonical import canonical_json, payload_digest

JPEG = b"\xff\xd8\xff\xe0" + os.urandom(256) + b"\xff\xd9"


def _der(tag: int, value: bytes) -> bytes:
    n = len(value)
    length = bytes([n]) if n < 128 else bytes([0x82, n >> 8, n & 0xFF])
    return bytes([tag]) + length + value


def key_description(challenge: bytes, security_level: int = 1) -> bytes:
    return _der(
        0x30,
        _der(0x02, b"\x04")
        + _der(0x0A, bytes([security_level]))
        + _der(0x02, b"\x04")
        + _der(0x0A, bytes([security_level]))
        + _der(0x04, challenge)
        + _der(0x30, b""),
    )


def _name(cn: str) -> x509.Name:
    return x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, cn)])


def _build(
    subject: str, issuer: str, public_key, signer, extension: bytes | None = None, *, ca: bool = False, now: dt.datetime | None = None
) -> x509.Certificate:
    now = now or dt.datetime.now(dt.UTC)
    builder = (
        x509.CertificateBuilder()
        .subject_name(_name(subject))
        .issuer_name(_name(issuer))
        .public_key(public_key)
        .serial_number(x509.random_serial_number())
        .not_valid_before(now - dt.timedelta(days=1))
        .not_valid_after(now + dt.timedelta(days=1))
    )
    if ca:
        builder = builder.add_extension(x509.BasicConstraints(ca=True, path_length=None), critical=True)
    if extension is not None:
        builder = builder.add_extension(x509.UnrecognizedExtension(ATTESTATION_OID, extension), critical=False)
    return builder.sign(signer, hashes.SHA256())


def _b64_cert(cert: x509.Certificate) -> str:
    return base64.b64encode(cert.public_bytes(serialization.Encoding.DER)).decode()


def attested_chain_b64(
    public_key, attestation_challenge: bytes | None, *, root_key=None, at: dt.datetime | None = None, security_level: int = 1
) -> list[str]:
    """Leaf (carrying public_key and, optionally, the attestation extension) issued by a test root (fresh unless given)."""
    root_key = root_key or ec.generate_private_key(ec.SECP256R1())
    extension = key_description(attestation_challenge, security_level) if attestation_challenge else None
    root = _build("Test Root", "Test Root", root_key.public_key(), root_key, ca=True, now=at)
    leaf = _build("Test Leaf", "Test Root", public_key, root_key, extension, now=at)
    return [_b64_cert(leaf), _b64_cert(root)]


def root_pem(chain_b64: list[str]) -> bytes:
    """PEM of the last certificate in a chain, i.e. what an operator would pin."""
    cert = x509.load_der_x509_certificate(base64.b64decode(chain_b64[-1]))
    return cert.public_bytes(serialization.Encoding.PEM)


@dataclass
class Device:
    attestation_challenge: bytes | None = None
    root_key: ec.EllipticCurvePrivateKey | None = None
    at: dt.datetime | None = None
    security_level: int = 1
    key: ec.EllipticCurvePrivateKey = field(default_factory=lambda: ec.generate_private_key(ec.SECP256R1()))

    def __post_init__(self) -> None:
        self.chain_b64 = attested_chain_b64(
            self.key.public_key(), self.attestation_challenge, root_key=self.root_key, at=self.at, security_level=self.security_level
        )

    def submission(self, claim_id: str, nonce: str, jpeg: bytes = JPEG, capture_label: str | None = None,
                   capture_diagnostics: dict[str, Any] | None = None,
                   evidence_frames: list[tuple[bytes, int]] | None = None) -> dict[str, Any]:
        """[evidence_frames] are (JPEG bytes, offset_ms) pairs; their hashes are signed, the bytes are uploaded."""
        signals: dict[str, Any] = {"spearman_rho": 0.74, "roi_homography_residual": 4.82, "latency_ms": 620}
        if capture_diagnostics is not None:
            signals["capture_diagnostics"] = capture_diagnostics
        verdict = "CAPTURE_CHECKS_PASSED"
        device = {"model": "Test Device", "os_version": "15"}
        telemetry = {
            "schema_version": "1.0.0",
            "claim_id": claim_id,
            "nonce": nonce,
            "verdict": verdict,
            "signals": signals,
            "device": device,
        }
        if capture_label is not None:
            telemetry["capture_label"] = capture_label
        if evidence_frames is not None:
            telemetry["evidence_frames"] = [
                {"sha256": hashlib.sha256(data).hexdigest(), "offset_ms": offset} for data, offset in evidence_frames
            ]
        digest = payload_digest(jpeg, canonical_json(telemetry))
        signature = self.key.sign(digest, ec.ECDSA(hashes.SHA256()))
        body = {
            "schema_version": "1.0.0",
            "claim_id": claim_id,
            "nonce": nonce,
            "verdict": verdict,
            "signals": dict(signals),
            "device": dict(device),
            "telemetry": telemetry,
            "keyframe_jpeg_b64": base64.b64encode(jpeg).decode(),
            "signature_b64": base64.b64encode(signature).decode(),
            "attestation_cert_chain_b64": self.chain_b64,
        }
        if capture_label is not None:
            body["capture_label"] = capture_label
        if evidence_frames is not None:
            body["evidence_frames_jpeg_b64"] = [base64.b64encode(data).decode() for data, _ in evidence_frames]
        return body
