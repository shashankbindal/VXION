import { describe, expect, it } from "vitest";
import { type Claim } from "./api";
import { type ClaimQuery, countByVerdict, DEFAULT_QUERY, filterClaims } from "./claims";
import { buildEvidenceExport, evidenceFilename } from "./evidence";
import { attestationTrustCopy, checkLabel, timeline, verdictCopy } from "./verdict";
import { VERDICTS } from "./api";

const make = (id: string, over: Partial<Claim> = {}): Claim => ({
  id, claimId: `CLM-${id}`, verdict: "CAPTURE_CHECKS_PASSED", signals: {}, device: {},
  receivedAt: "2026-12-19T10:00:00Z", nonceOk: true, signatureValid: true, verified: true, reason: "OK",
  attestation: "present", attestationSecurityLevel: "TRUSTED_ENVIRONMENT", attestationChallengeMatch: true,
  payloadSha256: "ab".repeat(32), tampered: false, reviewStatus: "NEW", ...over,
});

describe("claim list logic", () => {
  const claims = [
    make("a", { receivedAt: "2026-12-19T09:00:00Z" }),
    make("b", { verdict: "RECAPTURE_SUSPECTED", receivedAt: "2026-12-19T11:00:00Z" }),
    make("c", { verdict: "RECAPTURE_SUSPECTED", receivedAt: "2026-12-19T10:00:00Z" }),
  ];
  it("counts every verdict, including zeros", () => {
    expect(countByVerdict(claims)).toEqual({
      CAPTURE_CHECKS_PASSED: 1, RECAPTURE_SUSPECTED: 2, INSUFFICIENT_EVIDENCE: 0, ACCESSIBLE_FALLBACK: 0,
    });
  });
  it("filters and sorts without mutating the input", () => {
    const now = new Date("2026-12-19T12:00:00Z");
    const ids = (query: Partial<ClaimQuery>) => filterClaims(claims, { ...DEFAULT_QUERY, ...query }, now).map((c) => c.id);
    expect(ids({})).toEqual(["b", "c", "a"]);
    expect(ids({ order: "oldest" })).toEqual(["a", "c", "b"]);
    expect(ids({ verdict: "RECAPTURE_SUSPECTED", order: "oldest" })).toEqual(["c", "b"]);
    expect(ids({ verdict: "INSUFFICIENT_EVIDENCE" })).toEqual([]);
    expect(claims.map((c) => c.id)).toEqual(["a", "b", "c"]);
  });
});

describe("timeline", () => {
  it("lists the five steps in order for a clean claim", () => {
    const steps = timeline(make("a"));
    expect(steps.map((s) => s.id)).toEqual(["nonce", "capture", "signature", "attestation", "verdict"]);
    expect(steps.filter((s) => s.tone === "fail")).toEqual([]);
  });
  it("attaches the failure reason to the failing step only", () => {
    const steps = timeline(make("a", { signatureValid: false, verified: false, reason: "SIGNATURE_INVALID" }));
    expect(steps.find((s) => s.id === "signature")).toMatchObject({ tone: "fail", detail: "Signature does not match the payload" });
    expect(steps.find((s) => s.id === "nonce")?.tone).toBe("pass");
    expect(steps.find((s) => s.id === "verdict")?.detail).toMatch(/unconfirmed/);
  });
  it("flags missing attestation as a warning and a challenge mismatch as a failure", () => {
    const none = timeline(make("a", { attestation: "absent", attestationSecurityLevel: null, attestationChallengeMatch: null }));
    expect(none.find((s) => s.id === "attestation")?.tone).toBe("warn");
    const bad = timeline(make("a", { attestationChallengeMatch: false }));
    expect(bad.find((s) => s.id === "attestation")?.tone).toBe("fail");
  });
});

describe("explanations", () => {
  it("keeps the human reviewer as decision-maker and never claims approval or fraud", () => {
    for (const verdict of VERDICTS) {
      const { explanation } = verdictCopy(verdict);
      expect(explanation).toMatch(/decision stays with you/);
      expect(explanation).not.toMatch(/approved\b|fraud confirmed|is fraud|is genuine|is authentic/i);
    }
  });
});

describe("evidence export", () => {
  it("includes the claim, explanation, timeline and a notice, with a safe filename", () => {
    const claim = make("abcdef123456", { claimId: "CLM/2026 x" });
    const out = buildEvidenceExport(claim, new Date("2026-12-20T00:00:00Z"));
    expect(out.exportedAtUtc).toBe("2026-12-20T00:00:00.000Z");
    expect(out.claim).toBe(claim);
    expect(out.timeline).toHaveLength(5);
    expect(out.notice).toMatch(/not a refund approval/);
    expect(evidenceFilename(claim)).toBe("vixion-evidence-CLM_2026_x-abcdef12.json");
  });
});

const IDS = ["NONCE_ISSUED", "NONCE_CLAIM_BOUND", "NONCE_UNUSED", "NONCE_FRESH", "CERT_CHAIN", "ATTESTATION_ANCHOR",
  "ATTESTATION_CHALLENGE", "ATTESTATION_SECURITY_LEVEL", "SIGNATURE", "TELEMETRY_BINDING"] as const;
const withIntegrity = (steps: { id: string; status: "PASSED" | "FAILED" | "WARNING" | "SKIPPED"; reason?: string | null; detail?: string | null }[], over: Partial<Claim> = {}) =>
  make("i", { integrity: { payloadSha256: "ab".repeat(32), steps: steps.map((s) => ({ reason: null, detail: null, ...s })) }, ...over });

describe("integrity timeline", () => {
  it("uses the real steps in order with plain labels, then the verdict", () => {
    const steps = timeline(withIntegrity(IDS.map((id) => ({ id, status: "PASSED" as const }))));
    expect(steps.map((s) => s.id)).toEqual([...IDS, "verdict"]);
    expect(steps[5]?.title).toBe("Chain checked against Google's roots");
    expect(steps.slice(0, 10).every((s) => s.title !== s.id && s.tone === "pass")).toBe(true);
  });
  it("maps every status to a tone and word, and surfaces detail or the failure reason", () => {
    const steps = timeline(withIntegrity([
      { id: "SIGNATURE", status: "FAILED", reason: "SIGNATURE_INVALID" },
      { id: "ATTESTATION_ANCHOR", status: "WARNING", detail: "No roots configured" },
      { id: "NONCE_FRESH", status: "SKIPPED" },
      { id: "SOMETHING_NEW", status: "PASSED" },
    ]));
    expect(steps[0]).toMatchObject({ tone: "fail", result: "Failed", detail: "Signature does not match the payload" });
    expect(steps[1]).toMatchObject({ tone: "warn", result: "Needs attention", detail: "No roots configured" });
    expect(steps[2]).toMatchObject({ tone: "neutral", result: "Skipped" });
    expect(steps[3]?.title).toBe("Something new");
  });
  it("falls back to the five-step timeline when integrity is missing or has no steps", () => {
    expect(timeline(make("a")).map((s) => s.id)).toHaveLength(5);
    expect(timeline(withIntegrity([])).map((s) => s.id)).toEqual(["nonce", "capture", "signature", "attestation", "verdict"]);
  });
});

describe("attestation trust wording", () => {
  it("never calls UNANCHORED trusted", () => {
    const copy = attestationTrustCopy(make("a", { attestationTrust: "UNANCHORED" }));
    expect(copy?.text).toMatch(/internally consistent/);
    expect(copy?.text).toMatch(/not checked against Google's roots/);
    expect(copy?.tone).toBe("warn");
    expect(copy?.label).not.toMatch(/^trusted/i);
  });
  it("is undefined when unknown and falls back to the integrity record", () => {
    expect(attestationTrustCopy(make("a"))).toBeUndefined();
    expect(attestationTrustCopy(withIntegrity([], { attestationTrust: undefined, integrity: { payloadSha256: "x", steps: [], attestationTrust: "TRUSTED" } }))?.tone).toBe("pass");
  });
});

describe("check labels", () => {
  it("labels the new app ids and tolerates unknown ones", () => {
    for (const id of ["LOW_RELIEF_EVIDENCE", "DEPTH_CONTRADICTS_GEOMETRY", "BACKGROUND_LEAKAGE", "RELIEF_EVIDENCE", "DEPTH_VETO"]) {
      expect(checkLabel(id)).not.toBe(id);
      expect(checkLabel(id)).not.toMatch(/_/);
    }
    expect(checkLabel("BRAND_NEW_CHECK")).toBe("Brand new check");
    expect(checkLabel("")).toBe("");
  });
});

describe("export with integrity", () => {
  it("carries the integrity record and trust", () => {
    const claim = withIntegrity([{ id: "SIGNATURE", status: "PASSED" }], { attestationTrust: "UNANCHORED" });
    const out = buildEvidenceExport(claim);
    expect(out.claim.integrity?.payloadSha256).toBe("ab".repeat(32));
    expect(out.claim.attestationTrust).toBe("UNANCHORED");
    expect(out.timeline[0]?.step).toBe("Signature matches the signed data");
  });
});
