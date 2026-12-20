import { describe, expect, it } from "vitest";
import { type Claim, VERDICTS } from "./api";
import { reasonText, verdictCopy, verification } from "./verdict";

describe("verdictCopy", () => {
  it("uses honest wording for a passing capture", () => {
    const copy = verdictCopy("CAPTURE_CHECKS_PASSED");
    expect(`${copy.label} — ${copy.guidance}`).toBe("Capture checks passed — Proceed to ordinary claim checks");
    expect(copy.tone).toBe("pass");
  });

  it("uses honest wording for a suspected recapture", () => {
    const copy = verdictCopy("RECAPTURE_SUSPECTED");
    expect(`${copy.label} — ${copy.guidance}`).toBe("Recapture suspected — Retry or human review");
  });

  it("never claims approval or fraud for any verdict", () => {
    for (const verdict of VERDICTS) {
      const { label, guidance } = verdictCopy(verdict);
      expect(`${label} ${guidance}`).not.toMatch(/auto.?approved|fraud confirmed|refund approved/i);
    }
  });
});

const base: Claim = {
  id: "u1",
  claimId: "CLM-1",
  verdict: "CAPTURE_CHECKS_PASSED",
  signals: {},
  device: {},
  receivedAt: "2026-12-19T10:00:00Z",
  nonceOk: true,
  signatureValid: true,
  verified: true,
  reason: "OK",
  attestation: "present",
  attestationSecurityLevel: "STRONGBOX",
  attestationChallengeMatch: true,
  payloadSha256: "ab".repeat(32),
  tampered: false,
  reviewStatus: "NEW",
};

describe("verification", () => {
  it("reports a fully verified claim", () => {
    const labels = verification(base).map((c) => c.label);
    expect(labels).toEqual([
      "VERIFIED",
      "Nonce fresh and single-use",
      "Key attestation: STRONGBOX",
      "Attestation challenge matches nonce",
    ]);
  });

  it("flags a failed signature, bad nonce, absent attestation and tampering", () => {
    const checks = verification({
      ...base,
      verified: false,
      signatureValid: false,
      nonceOk: false,
      attestation: "absent",
      attestationSecurityLevel: null,
      attestationChallengeMatch: null,
      tampered: true,
    });
    expect(checks.map((c) => c.label)).toEqual([
      "SIGNATURE FAILED",
      "Nonce invalid or expired",
      "Key attestation absent",
      "Telemetry tampered (demo)",
    ]);
    expect(checks[0]?.tone).toBe("fail");
  });

  it("distinguishes a valid signature that failed another check", () => {
    expect(verification({ ...base, verified: false, reason: "NONCE_REUSED" })[0]?.label).toBe("NOT VERIFIED");
  });
});

describe("reasonText", () => {
  it("treats OK as no failure and maps the rest to readable text", () => {
    expect(reasonText("OK")).toBeNull();
    expect(reasonText("NONCE_REUSED")).toMatch(/already used/);
  });
});
