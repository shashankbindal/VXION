"""Android Key Attestation extension (OID 1.3.6.1.4.1.11129.2.1.17) parsing.

Only the leading fields of the KeyDescription SEQUENCE are decoded
(attestationSecurityLevel and attestationChallenge); this needs a tiny DER reader,
not a full ASN.1 library.
"""

from dataclasses import dataclass

from cryptography import x509
from cryptography.x509.oid import ObjectIdentifier

ATTESTATION_OID = ObjectIdentifier("1.3.6.1.4.1.11129.2.1.17")

_TAG_SEQUENCE = 0x30
_TAG_ENUMERATED = 0x0A
_TAG_OCTET_STRING = 0x04
_SECURITY_LEVELS = {0: "SOFTWARE", 1: "TRUSTED_ENVIRONMENT", 2: "STRONGBOX"}
HARDWARE_LEVELS = frozenset({"TRUSTED_ENVIRONMENT", "STRONGBOX"})


@dataclass(frozen=True)
class KeyAttestation:
    security_level: str
    challenge: bytes


def _read_tlv(buf: bytes, pos: int) -> tuple[int, bytes, int]:
    """Return (tag, value, next_pos) of the DER element at pos."""
    if pos + 2 > len(buf):
        raise ValueError("truncated DER element")
    tag, length = buf[pos], buf[pos + 1]
    pos += 2
    if length & 0x80:
        n = length & 0x7F
        if n == 0 or n > 4 or pos + n > len(buf):
            raise ValueError("invalid DER length")
        length = int.from_bytes(buf[pos : pos + n], "big")
        pos += n
    if pos + length > len(buf):
        raise ValueError("DER length exceeds buffer")
    return tag, buf[pos : pos + length], pos + length


def parse_key_description(der: bytes) -> KeyAttestation:
    tag, body, _ = _read_tlv(der, 0)
    if tag != _TAG_SEQUENCE:
        raise ValueError("KeyDescription is not a SEQUENCE")
    fields: list[tuple[int, bytes]] = []
    pos = 0
    while pos < len(body) and len(fields) < 5:
        field_tag, value, pos = _read_tlv(body, pos)
        fields.append((field_tag, value))
    if len(fields) < 5:
        raise ValueError("KeyDescription too short")
    level_tag, level = fields[1]
    challenge_tag, challenge = fields[4]
    if level_tag != _TAG_ENUMERATED or challenge_tag != _TAG_OCTET_STRING:
        raise ValueError("unexpected KeyDescription layout")
    return KeyAttestation(
        security_level=_SECURITY_LEVELS.get(int.from_bytes(level, "big"), "UNKNOWN"),
        challenge=challenge,
    )


def extract_attestation(cert: x509.Certificate) -> KeyAttestation | None:
    """Return the parsed attestation extension of cert, or None if absent."""
    try:
        extension = cert.extensions.get_extension_for_oid(ATTESTATION_OID)
    except x509.ExtensionNotFound:
        return None
    return parse_key_description(extension.value.value)


def challenge_matches(challenge: bytes, nonce_hex: str) -> bool:
    """Accept the nonce as raw bytes or as its ASCII hex string."""
    return challenge in (bytes.fromhex(nonce_hex), nonce_hex.encode("ascii"))
