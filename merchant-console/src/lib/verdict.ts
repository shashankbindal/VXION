import { type AttestationTrust, type Claim, REASONS, type Reason, type StepStatus, type Verdict } from "./api";

export type Tone = "pass" | "warn" | "fail" | "neutral";

interface VerdictCopy {
  label: string;
  guidance: string;
  /** Plain-language meaning for the reviewer. Never an approval or an accusation. */
  explanation: string;
  tone: Tone;
}

/** Honest wording: a verdict is a capture check, never an approval or an accusation. */
const VERDICT_COPY: Record<Verdict, VerdictCopy> = {
  CAPTURE_CHECKS_PASSED: {
    label: "Capture checks passed",
    guidance: "Proceed to ordinary claim checks",
    explanation:
      "The phone's sideways sweep showed the kind of depth and motion a real object produces, and the capture checks passed. This does not approve the refund or vouch for the claim. Continue with your ordinary claim checks; the decision stays with you.",
    tone: "pass",
  },
  RECAPTURE_SUSPECTED: {
    label: "Recapture suspected",
    guidance: "Retry or human review",
    explanation:
      "The sweep looked flatter than a real object would, which can happen when a screen or print is photographed. This is a signal, not proof of fraud, and a flat real item can look similar. A person should review the claim or ask the customer to retry; the decision stays with you.",
    tone: "fail",
  },
  INSUFFICIENT_EVIDENCE: {
    label: "Insufficient evidence",
    guidance: "Retry or human review",
    explanation:
      "The capture could not support a confident result, for example too little movement, too few trackable points, or a poor fit. Nothing is concluded about the claim. Ask the customer to retry or review it by hand; the decision stays with you.",
    tone: "warn",
  },
  ACCESSIBLE_FALLBACK: {
    label: "Standard review requested",
    guidance: "Customer opted out of the motion sweep; review without capture analysis",
    explanation:
      "The customer chose the standard review path instead of the motion sweep, so no capture analysis was done. This is a supported option, not a warning sign. Review the claim by your ordinary process; the decision stays with you.",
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

export interface TimelineStep {
  id: string;
  title: string;
  result: string;
  tone: Tone;
  detail?: string;
}

const NONCE_REASONS: readonly Reason[] = ["NONCE_UNKNOWN", "NONCE_CLAIM_MISMATCH", "NONCE_EXPIRED", "NONCE_REUSED"];
const SIGNATURE_REASONS: readonly Reason[] = ["SIGNATURE_INVALID", "TELEMETRY_MISMATCH"];
const ATTESTATION_REASONS: readonly Reason[] = ["CERT_CHAIN_INVALID", "ATTESTATION_CHALLENGE_MISMATCH"];

const stepDetail = (claim: Claim, reasons: readonly Reason[]) =>
  reasons.includes(claim.reason) ? (reasonText(claim.reason) ?? undefined) : undefined;

const STEP_LABELS: Record<string, string> = {
  NONCE_ISSUED: "Challenge was issued by this server",
  NONCE_CLAIM_BOUND: "Challenge belongs to this claim",
  NONCE_UNUSED: "Challenge not used before",
  NONCE_FRESH: "Challenge was still fresh",
  CERT_CHAIN: "Certificate chain is well formed",
  ATTESTATION_ANCHOR: "Chain checked against Google's roots",
  ATTESTATION_CHALLENGE: "Attestation is bound to the challenge",
  ATTESTATION_SECURITY_LEVEL: "Key is hardware-backed",
  SIGNATURE: "Signature matches the signed data",
  TELEMETRY_BINDING: "Reported fields match the signed data",
  EVIDENCE_FRAMES: "Extra frames match the signed hashes",
};

const STEP_STATUS: Record<StepStatus, { result: string; tone: Tone }> = {
  PASSED: { result: "Passed", tone: "pass" },
  FAILED: { result: "Failed", tone: "fail" },
  WARNING: { result: "Needs attention", tone: "warn" },
  SKIPPED: { result: "Skipped", tone: "neutral" },
};

const humanize = (id: string) => {
  const text = id.replaceAll("_", " ").toLowerCase();
  return text.charAt(0).toUpperCase() + text.slice(1);
};

export function stepLabel(id: string): string {
  return STEP_LABELS[id] ?? humanize(id);
}

const isKnownReason = (reason: string): reason is Exclude<Reason, "OK"> => reason !== "OK" && (REASONS as readonly string[]).includes(reason);

function integrityTimeline(claim: Claim): TimelineStep[] {
  const steps = (claim.integrity?.steps ?? []).map((step): TimelineStep => {
    const failureText = step.status === "FAILED" && step.reason !== null && isKnownReason(step.reason) ? REASON_TEXT[step.reason] : undefined;
    return {
      id: step.id,
      title: stepLabel(step.id),
      ...STEP_STATUS[step.status],
      detail: step.detail ?? failureText,
    };
  });
  return [...steps, verdictStep(claim)];
}

function verdictStep(claim: Claim): TimelineStep {
  const copy = verdictCopy(claim.verdict);
  return {
    id: "verdict",
    title: "Verdict",
    result: copy.label,
    tone: copy.tone,
    detail: claim.verified ? undefined : "Not fully verified, so treat this result as unconfirmed",
  };
}

/** The evidence trail in the order it happened. Uses the backend's integrity steps when it sent them. */
export function timeline(claim: Claim): TimelineStep[] {
  if (claim.integrity && claim.integrity.steps.length > 0) return integrityTimeline(claim);
  return legacyTimeline(claim);
}

function legacyTimeline(claim: Claim): TimelineStep[] {
  const level = (claim.attestationSecurityLevel ?? "UNKNOWN").replaceAll("_", " ").toLowerCase();
  const challenge =
    claim.attestationChallengeMatch === null
      ? undefined
      : claim.attestationChallengeMatch
        ? "Attestation challenge matches the nonce"
        : "Attestation challenge does not match the nonce";
  const attestationFailed = claim.attestationChallengeMatch === false || ATTESTATION_REASONS.includes(claim.reason);
  return [
    {
      id: "nonce",
      title: "Nonce issued",
      result: claim.nonceOk ? "Fresh, single-use challenge accepted" : "Challenge rejected",
      tone: claim.nonceOk ? "pass" : "fail",
      detail: claim.nonceOk ? undefined : stepDetail(claim, NONCE_REASONS),
    },
    {
      id: "capture",
      title: "Capture received",
      result: claim.verdict === "ACCESSIBLE_FALLBACK" ? "Standard review path, no sweep" : "Sweep and keyframe received",
      tone: "neutral",
      detail: new Date(claim.receivedAt).toLocaleString(),
    },
    {
      id: "signature",
      title: "Signature verified",
      result: claim.signatureValid ? "Signature matches the payload" : "Signature check failed",
      tone: claim.signatureValid ? "pass" : "fail",
      detail: claim.signatureValid ? undefined : stepDetail(claim, SIGNATURE_REASONS),
    },
    {
      id: "attestation",
      title: "Attestation status",
      result: claim.attestation === "present" ? `Key attestation present (${level})` : "No key attestation",
      tone: attestationFailed ? "fail" : claim.attestation === "present" ? "pass" : "warn",
      detail: [challenge, stepDetail(claim, ATTESTATION_REASONS)].filter(Boolean).join(". ") || undefined,
    },
    verdictStep(claim),
  ];
}

interface TrustCopy {
  label: string;
  text: string;
  tone: Tone;
}

/** Plain words for how far the key attestation can be believed. Only TRUSTED means anchored to Google. */
const TRUST_COPY: Record<AttestationTrust, TrustCopy> = {
  TRUSTED: {
    label: "Anchored to Google",
    text: "The key attestation chain was checked against Google's roots, the challenge matches, and the key is hardware-backed.",
    tone: "pass",
  },
  UNANCHORED: {
    label: "Not checked against Google",
    text: "The attestation chain is internally consistent, but it was not checked against Google's roots, so it is not proven to come from genuine hardware. Treat it as unconfirmed.",
    tone: "warn",
  },
  SOFTWARE_ONLY: {
    label: "Software-backed key",
    text: "The attestation says the signing key lives in software, not secure hardware, so it gives weaker assurance about the device.",
    tone: "warn",
  },
  UNTRUSTED: {
    label: "Attestation not trusted",
    text: "The attestation could not be relied on: the chain is unusable, is not anchored to the configured roots, or carries the wrong challenge.",
    tone: "fail",
  },
  ABSENT: {
    label: "No attestation",
    text: "The device sent no key attestation, so nothing vouches for the signing key.",
    tone: "warn",
  },
};

export function attestationTrustCopy(claim: Claim): TrustCopy | undefined {
  const trust = claim.attestationTrust ?? claim.integrity?.attestationTrust;
  return trust ? TRUST_COPY[trust] : undefined;
}

const CHECK_LABELS: Record<string, string> = {
  LOW_RELIEF_EVIDENCE: "Too little depth to tell a flat picture from a low-relief item (sweep too short)",
  DEPTH_CONTRADICTS_GEOMETRY: "Depth model disagrees with the measured motion, held for review",
  BACKGROUND_LEAKAGE: "Flat item against a 3-D background",
  RELIEF_EVIDENCE: "Sweep long enough to judge low relief",
  DEPTH_VETO: "Depth model cross-check (can only downgrade a pass)",
  FUSED_SCORE: "Combined depth and motion score",
  TOO_FEW_KEYPOINTS: "Too few trackable details",
  TOO_LITTLE_TRANSLATION: "Not enough sideways movement",
  SCORE_IN_UNCERTAIN_BAND: "Measurements fell between the pass and suspect thresholds",
};

/** Readable label for an app assessment reason or deciding check id; unknown ids are humanised, never rejected. */
export function checkLabel(id: string): string {
  return CHECK_LABELS[id] ?? humanize(id);
}
