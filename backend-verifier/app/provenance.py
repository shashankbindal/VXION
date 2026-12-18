"""Certificate chain parsing and ECDSA P-256 signature verification."""

from dataclasses import dataclass

from cryptography import x509
from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import ec

from app.attestation import KeyAttestation, extract_attestation


class ChainError(ValueError):
    """The submitted certificate chain is unusable."""


@dataclass(frozen=True)
class Chain:
    certs: list[x509.Certificate]
    leaf: x509.Certificate
    attestation: KeyAttestation | None


def parse_chain(chain_der: list[bytes]) -> Chain:
    """Parse DER certs (leaf first), check issuer links and the leaf key type.

    Chain links are verified structurally; anchoring to roots is app.trust.anchor_chain.
    """
    try:
        certs = [x509.load_der_x509_certificate(der) for der in chain_der]
        for child, issuer in zip(certs, certs[1:]):
            child.verify_directly_issued_by(issuer)
        attestation = extract_attestation(certs[0])
    except (ValueError, TypeError, InvalidSignature) as exc:
        raise ChainError(str(exc)) from exc
    key = certs[0].public_key()
    if not (isinstance(key, ec.EllipticCurvePublicKey) and key.curve.name == "secp256r1"):
        raise ChainError("leaf public key is not ECDSA P-256")
    return Chain(certs=certs, leaf=certs[0], attestation=attestation)


def signature_valid(leaf: x509.Certificate, signature_der: bytes, digest: bytes) -> bool:
    """Verify SHA256withECDSA(DER) over the payload digest h with the leaf key."""
    key = leaf.public_key()
    assert isinstance(key, ec.EllipticCurvePublicKey)  # guaranteed by parse_chain
    try:
        key.verify(signature_der, digest, ec.ECDSA(hashes.SHA256()))
    except InvalidSignature:
        return False
    return True
