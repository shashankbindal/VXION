"""Anchoring of the submitted attestation chain to operator-supplied root certificates.

Roots are loaded from a PEM file named by VIXION_ATTESTATION_ROOTS_PATH (Google's published
Android attestation roots, fetched out of band). Nothing is downloaded at runtime. Revocation
(Google's attestation status list) is not checked.
"""

from dataclasses import dataclass
from datetime import UTC, datetime
from enum import StrEnum
from pathlib import Path

from cryptography import x509
from cryptography.exceptions import InvalidSignature


class Anchor(StrEnum):
    UNANCHORED = "UNANCHORED"  # no roots configured: the chain was not checked against any root
    ANCHORED = "ANCHORED"
    UNTRUSTED = "UNTRUSTED"  # roots configured, chain does not lead to one of them (or is out of date)


@dataclass(frozen=True)
class AnchorResult:
    status: Anchor
    detail: str


def load_roots(path: Path | None) -> tuple[x509.Certificate, ...]:
    """Read PEM root certificates; a configured but unusable file is a startup error, never a silent downgrade."""
    if path is None:
        return ()
    roots = tuple(x509.load_pem_x509_certificates(path.read_bytes()))
    if not roots:
        raise ValueError(f"no certificates found in {path}")
    return roots


def _is_ca(cert: x509.Certificate) -> bool:
    try:
        return cert.extensions.get_extension_for_class(x509.BasicConstraints).value.ca
    except x509.ExtensionNotFound:
        return False


def anchor_chain(certs: list[x509.Certificate], roots: tuple[x509.Certificate, ...], now: float) -> AnchorResult:
    """Check validity windows, CA flags on issuers, and that the chain ends in (or is issued by) a pinned root.

    Link signatures between the submitted certificates are already verified by parse_chain.
    """
    if not roots:
        return AnchorResult(Anchor.UNANCHORED, "no attestation roots configured; chain links checked, not anchored")
    moment = datetime.fromtimestamp(now, UTC)
    for index, cert in enumerate(certs):
        if not cert.not_valid_before_utc <= moment <= cert.not_valid_after_utc:
            return AnchorResult(Anchor.UNTRUSTED, f"certificate {index} is outside its validity period")
    for index, issuer in enumerate(certs[1:], start=1):
        if not _is_ca(issuer):
            return AnchorResult(Anchor.UNTRUSTED, f"certificate {index} issues a certificate but is not a CA")
    top = certs[-1]
    for root in roots:
        if root == top:
            return AnchorResult(Anchor.ANCHORED, "chain ends in a pinned root")
        try:
            top.verify_directly_issued_by(root)
        except (ValueError, TypeError, InvalidSignature):
            continue
        if root.not_valid_before_utc <= moment <= root.not_valid_after_utc and _is_ca(root):
            return AnchorResult(Anchor.ANCHORED, "chain is issued by a pinned root")
    return AnchorResult(Anchor.UNTRUSTED, "chain does not lead to a configured attestation root")
