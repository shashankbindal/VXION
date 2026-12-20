import { afterEach, describe, expect, it, vi } from "vitest";
import { ApiError, claimFrameUrl, claimImageUrl, fetchClaims, parseClaim, tamperClaim } from "./api";

const wire = {
  id: "7d4f0c1e-0000-4000-8000-000000000001",
  claim_id: "CLM-1",
  verdict: "CAPTURE_CHECKS_PASSED",
  signals: {
    spearman_rho: 0.74,
    roi_homography_residual: 4.82,
    depth_variance: 0.19,
    roi_keypoints: 64,
    inference_backend: "ONNX_CPU",
    latency_ms: 620,
  },
  device: { model: "Test Device", os_version: "15" },
  received_at_utc: "2026-12-19T10:00:00Z",
  nonce_ok: true,
  signature_valid: true,
  verified: true,
  reason: "OK",
  attestation: "present",
  attestation_security_level: "TRUSTED_ENVIRONMENT",
  attestation_challenge_match: true,
  payload_sha256: "ab".repeat(32),
  tampered: false,
  image_url: "/api/v1/claims/7d4f0c1e-0000-4000-8000-000000000001/image",
};

function mockFetch(response: Partial<Response> | Error) {
  const fn = vi.fn(async () => {
    if (response instanceof Error) throw response;
    return response as Response;
  });
  vi.stubGlobal("fetch", fn);
  return fn;
}

afterEach(() => vi.unstubAllGlobals());

describe("evidence frames", () => {
  const frame = (index: number, offset_ms: number) => ({ index, url: `/x/${index}`, sha256: "ab".repeat(32), offset_ms, size_bytes: 1000 });

  it("is absent for claims without frames", () => {
    expect(parseClaim(wire).evidenceFrames).toBeUndefined();
    expect(parseClaim({ ...wire, evidence_frames: null }).evidenceFrames).toBeUndefined();
    expect(parseClaim({ ...wire, evidence_frames: [] }).evidenceFrames).toBeUndefined();
  });

  it("maps frames in index order and drops malformed entries instead of failing the claim", () => {
    const claim = parseClaim({ ...wire, evidence_frames: [frame(2, 1800), { index: "x" }, frame(1, 900), { ...frame(3, -5) }] });
    expect(claim.evidenceFrames).toEqual([
      { index: 1, sha256: "ab".repeat(32), offsetMs: 900, sizeBytes: 1000 },
      { index: 2, sha256: "ab".repeat(32), offsetMs: 1800, sizeBytes: 1000 },
    ]);
  });

  it("builds the frame URL from the submission id", () => {
    expect(claimFrameUrl("a/b", 2)).toMatch(/\/api\/v1\/claims\/a%2Fb\/frames\/2$/);
  });
});

describe("parseClaim", () => {
  it("maps the wire format to the client model", () => {
    const claim = parseClaim(wire);
    expect(claim.id).toBe(wire.id);
    expect(claim.claimId).toBe("CLM-1");
    expect(claim.receivedAt).toBe("2026-12-19T10:00:00Z");
    expect(claim.attestationSecurityLevel).toBe("TRUSTED_ENVIRONMENT");
    expect(claim.tampered).toBe(false);
    expect(claim.signals.spearmanRho).toBe(0.74);
    expect(claim.device.osVersion).toBe("15");
    expect(claim.signatureValid).toBe(true);
    expect(claim.reason).toBe("OK");
  });

  it("accepts partial signals and null attestation fields", () => {
    const claim = parseClaim({
      ...wire,
      signals: { spearman_rho: 0.1 },
      attestation: "absent",
      attestation_security_level: null,
      attestation_challenge_match: null,
    });
    expect(claim.signals.latencyMs).toBeUndefined();
    expect(claim.attestationChallengeMatch).toBeNull();
  });

  it("accepts signed label values and handles older or unlabeled records", () => {
    expect(parseClaim({ ...wire, capture_label: "unlabeled" }).captureLabel).toBe("unlabeled");
    expect(parseClaim({ ...wire, capture_label: null }).captureLabel).toBeUndefined();
    expect(parseClaim(wire).captureLabel).toBeUndefined();
    expect(() => parseClaim({ ...wire, capture_label: "unknown" })).toThrow(/capture_label/);
  });

  it("reads signed capture diagnostics and leaves legacy claims usable", () => {
    expect(parseClaim(wire).signals.captureDiagnostics).toBeUndefined();
    const claim = parseClaim({
      ...wire,
      signals: {
        ...wire.signals,
        capture_diagnostics: {
          deciding_check: { id: "HOMOGRAPHY_SANITY", measured: "160 px", required: "100 px maximum" },
          residual_limit_px: 100,
          gyro_rotation_deg: null,
          roi_inliers: 12,
        },
      },
    });
    expect(claim.signals.captureDiagnostics).toMatchObject({
      decidingCheck: { id: "HOMOGRAPHY_SANITY", measured: "160 px", required: "100 px maximum" },
      residualLimitPx: 100,
      roiInliers: 12,
    });
    expect(claim.signals.captureDiagnostics?.gyroRotationDeg).toBeUndefined();
  });

  it("reads the rotation-corrected sideways movement and ignores a malformed one", () => {
    const withDiagnostics = (diagnostics: Record<string, unknown>) =>
      parseClaim({ ...wire, signals: { ...wire.signals, capture_diagnostics: diagnostics } }).signals.captureDiagnostics;
    expect(withDiagnostics({ compensated_horizontal_px: 61.2346 })?.compensatedHorizontalPx).toBe(61.2346);
    expect(withDiagnostics({ observed_horizontal_px: 11 })?.compensatedHorizontalPx).toBeUndefined(); // claim from an older build
    expect(withDiagnostics({ compensated_horizontal_px: "61" })?.compensatedHorizontalPx).toBeUndefined();
    expect(withDiagnostics({ compensated_horizontal_px: null })?.compensatedHorizontalPx).toBeUndefined();
  });

  it("rejects an unknown verdict", () => {
    expect(() => parseClaim({ ...wire, verdict: "AUTO_APPROVED" })).toThrow(ApiError);
  });

  it("rejects a mistyped signal and an unknown reason", () => {
    expect(() => parseClaim({ ...wire, signals: { latency_ms: "fast" } })).toThrow(/latency_ms/);
    expect(() => parseClaim({ ...wire, reason: "WHATEVER" })).toThrow(/reason/);
  });
});

describe("fetchClaims", () => {
  it("returns parsed claims", async () => {
    mockFetch({ ok: true, status: 200, json: async () => [wire] });
    await expect(fetchClaims()).resolves.toHaveLength(1);
  });

  it("raises a readable error on HTTP failure", async () => {
    mockFetch({ ok: false, status: 500 });
    await expect(fetchClaims()).rejects.toThrow("HTTP 500");
  });

  it("raises a readable error when the verifier is unreachable", async () => {
    mockFetch(new TypeError("network"));
    await expect(fetchClaims()).rejects.toThrow(/Cannot reach the verifier/);
  });
});

describe("tamperClaim", () => {
  it("reports unavailable on 404 so the UI can hide the control", async () => {
    mockFetch({ ok: false, status: 404 });
    await expect(tamperClaim("CLM-1")).resolves.toBe("unavailable");
  });

  it("explains a repeat tamper (409)", async () => {
    mockFetch({ ok: false, status: 409 });
    await expect(tamperClaim("x")).rejects.toThrow(/already tampered/);
  });

  it("POSTs to the claim's tamper endpoint", async () => {
    const fn = mockFetch({ ok: true, status: 200 });
    await expect(tamperClaim("CLM 1")).resolves.toBe("applied");
    expect(fn).toHaveBeenCalledWith(
      expect.stringMatching(/\/api\/v1\/claims\/CLM%201\/tamper$/),
      expect.objectContaining({ method: "POST", credentials: "include", headers: { "X-Requested-With": "vixion-console" } }),
    );
  });
});

describe("claimImageUrl", () => {
  it("builds an encoded image URL", () => {
    expect(claimImageUrl("A/B")).toMatch(/\/api\/v1\/claims\/A%2FB\/image$/);
  });
});

describe("optional trust and integrity fields", () => {
  const minimal = {
    id: "u", claim_id: "C", verdict: "CAPTURE_CHECKS_PASSED", signals: {}, device: {}, received_at_utc: "t",
    nonce_ok: true, signature_valid: true, verified: true, reason: "OK", attestation: "absent",
    attestation_security_level: null, attestation_challenge_match: null, payload_sha256: "x", tampered: false,
  };
  const integrity = {
    hash_algorithm: "SHA-256", payload_sha256: "aa", jpeg_sha256: "bb", telemetry_sha256: "cc", attestation_trust: "UNANCHORED",
    steps: [{ id: "SIGNATURE", status: "PASSED", reason: null, detail: null }, { id: "FUTURE_STEP", status: "FAILED", reason: "NEW_REASON", detail: "d" }],
  };
  it("parses them when present, ignoring unknown fields", () => {
    const claim = parseClaim({ ...minimal, new_field: 1, attestation_trust: "UNANCHORED", integrity });
    expect(claim.attestationTrust).toBe("UNANCHORED");
    expect(claim.integrity).toMatchObject({ payloadSha256: "aa", jpegSha256: "bb", telemetrySha256: "cc", attestationTrust: "UNANCHORED" });
    expect(claim.integrity?.steps[1]).toEqual({ id: "FUTURE_STEP", status: "FAILED", reason: "NEW_REASON", detail: "d" });
  });
  it("treats null as absent and never fails the claim on bad values", () => {
    expect(parseClaim({ ...minimal, attestation_trust: null, integrity: null })).toMatchObject({ attestationTrust: undefined, integrity: undefined });
    const bad = parseClaim({ ...minimal, attestation_trust: "WEIRD", integrity: { payload_sha256: 5, steps: "no" } });
    expect(bad.attestationTrust).toBeUndefined();
    expect(bad.integrity).toBeUndefined();
    const partial = parseClaim({ ...minimal, integrity: { payload_sha256: "aa", attestation_trust: 7, steps: [null, { id: "X", status: "MAYBE" }, { id: "SIGNATURE", status: "PASSED" }] } });
    expect(partial.integrity?.steps).toEqual([{ id: "SIGNATURE", status: "PASSED", reason: null, detail: null }]);
    expect(partial.integrity?.attestationTrust).toBeUndefined();
  });
});
