import type { Claim, Reason, Verdict } from "./api";

export type Tone = "pass" | "warn" | "fail" | "neutral";

interface VerdictCopy {
  label: string;
  guidance: string;
  tone: Tone;
}

/** Honest wording: a verdict is a capture check, never an approval or an accusation. */
const VERDICT_COPY: Record<Verdict, VerdictCopy> = {
  CAPTURE_CHECKS_PASSED: {
    label: "Capture checks passed",
    guidance: "Proceed to ordinary claim checks",
    tone: "pass",
  },
  RECAPTURE_SUSPECTED: {
    label: "Recapture suspected",
    guidance: "Retry or human review",
    tone: "fail",
  },
  INSUFFICIENT_EVIDENCE: {
    label: "Insufficient evidence",
    guidance: "Retry or human review",
    tone: "warn",
  },
  ACCESSIBLE_FALLBACK: {
    label: "Standard review requested",
    guidance: "Customer opted out of the motion sweep; review without capture analysis",
    tone: "neutral",
  },
};

export function verdictCopy(verdict: Verdict): VerdictCopy {
  return VERDICT_COPY[verdict];
}

const REASON_TEXT: Record<Exclude<Reason, "OK">, string> = {
  NONCE_UNKNOWN: "Nonce was never issued by this server",
  NONCE_CLAIM_MISMATCH: "Nonce was issued for a different claim",
  NONCE_EXPIRED: "Nonce expired before submission",
  NONCE_REUSED: "Nonce was already used (replayed submission)",
  CERT_CHAIN_INVALID: "Certificate chain is invalid",
  ATTESTATION_CHALLENGE_MISMATCH: "Key attestation challenge does not match the nonce",
  SIGNATURE_INVALID: "Signature does not match the payload",
  TELEMETRY_MISMATCH: "Signed telemetry differs from the reported fields",
};

/** Readable failure text, or null when verification passed. */
export function reasonText(reason: Reason): string | null {
  return reason === "OK" ? null : REASON_TEXT[reason];
}

export interface Check {
  label: string;
  tone: Tone;
}

export function verification(claim: Claim): Check[] {
  const checks: Check[] = [
    claim.verified
      ? { label: "VERIFIED", tone: "pass" }
      : claim.signatureValid
        ? { label: "NOT VERIFIED", tone: "fail" }
        : { label: "SIGNATURE FAILED", tone: "fail" },
    claim.nonceOk
      ? { label: "Nonce fresh and single-use", tone: "pass" }
      : { label: "Nonce invalid or expired", tone: "fail" },
    claim.attestation === "present"
      ? { label: `Key attestation: ${(claim.attestationSecurityLevel ?? "UNKNOWN").replace("_", " ")}`, tone: "pass" }
      : { label: "Key attestation absent", tone: "warn" },
  ];
  if (claim.attestationChallengeMatch !== null) {
    checks.push(
      claim.attestationChallengeMatch
        ? { label: "Attestation challenge matches nonce", tone: "pass" }
        : { label: "Attestation challenge mismatch", tone: "fail" },
    );
  }
  if (claim.tampered) checks.push({ label: "Telemetry tampered (demo)", tone: "warn" });
  return checks;
}
