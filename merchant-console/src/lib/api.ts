/**
 * Single typed boundary to the VIXION FastAPI verifier.
 * If the backend contract changes, this is the only file that needs editing.
 */

export const VERDICTS = [
  "CAPTURE_CHECKS_PASSED",
  "RECAPTURE_SUSPECTED",
  "INSUFFICIENT_EVIDENCE",
  "ACCESSIBLE_FALLBACK",
] as const;
export type Verdict = (typeof VERDICTS)[number];

const CAPTURE_LABELS = ["real", "screen_replay", "print_replay", "flat_legit", "unlabeled"] as const;
type CaptureLabel = (typeof CAPTURE_LABELS)[number];

export type Attestation = "present" | "absent";

export const REASONS = [
  "OK",
  "NONCE_UNKNOWN",
  "NONCE_CLAIM_MISMATCH",
  "NONCE_EXPIRED",
  "NONCE_REUSED",
  "CERT_CHAIN_INVALID",
  "ATTESTATION_CHALLENGE_MISMATCH",
  "SIGNATURE_INVALID",
  "TELEMETRY_MISMATCH",
] as const;
export type Reason = (typeof REASONS)[number];

export const SECURITY_LEVELS = ["SOFTWARE", "TRUSTED_ENVIRONMENT", "STRONGBOX"] as const;
export type SecurityLevel = (typeof SECURITY_LEVELS)[number];

export const ATTESTATION_TRUSTS = ["TRUSTED", "UNANCHORED", "SOFTWARE_ONLY", "UNTRUSTED", "ABSENT"] as const;
export type AttestationTrust = (typeof ATTESTATION_TRUSTS)[number];

export const STEP_STATUSES = ["PASSED", "FAILED", "WARNING", "SKIPPED"] as const;
export type StepStatus = (typeof STEP_STATUSES)[number];

export interface IntegrityStep {
  /** Kept as a string so a step id added by a newer backend still renders. */
  id: string;
  status: StepStatus;
  /** Backend reason code when the step failed; a string so unknown codes survive. */
  reason: string | null;
  detail: string | null;
}

export interface Integrity {
  hashAlgorithm?: string;
  payloadSha256: string;
  jpegSha256?: string;
  telemetrySha256?: string;
  attestationTrust?: AttestationTrust;
  steps: IntegrityStep[];
}

export interface CaptureDiagnostics {
  assessmentReason?: string;
  decidingCheck?: { id: string; measured: string; required: string };
  slideMs?: number;
  observedHorizontalPx?: number;
  /** Sideways movement after the gyro rotation is removed; absent on claims signed by older builds. */
  compensatedHorizontalPx?: number;
  translationPx?: number;
  gyroRotationDeg?: number;
  roiFitMethod?: string;
  roiInliers?: number;
  residualLimitPx?: number;
}

/** The backend treats signals as an open object, so every field is optional here. */
export interface Signals {
  spearmanRho?: number;
  roiHomographyResidual?: number;
  depthVariance?: number;
  roiKeypoints?: number;
  inferenceBackend?: string;
  latencyMs?: number;
  captureDiagnostics?: CaptureDiagnostics;
}

/** An extra frame from the same sweep; the backend lists only frames whose bytes matched the signed hashes. */
export interface EvidenceFrame {
  /** 1-based among the extra frames; the keyframe is not numbered here. */
  index: number;
  sha256: string;
  /** Signed time after the keyframe. */
  offsetMs: number;
  sizeBytes: number;
}

export interface Claim {
  /** Unique per submission; used for selection and every per-record endpoint. */
  id: string;
  /** Merchant-facing claim reference; may repeat across submissions. */
  claimId: string;
  captureLabel?: CaptureLabel;
  verdict: Verdict;
  signals: Signals;
  device: { model?: string; osVersion?: string };
  receivedAt: string;
  nonceOk: boolean;
  signatureValid: boolean;
  verified: boolean;
  reason: Reason;
  attestation: Attestation;
  attestationSecurityLevel: SecurityLevel | null;
  attestationChallengeMatch: boolean | null;
  payloadSha256: string;
  tampered: boolean;
  /** Absent for claims stored before the backend recorded it. */
  attestationTrust?: AttestationTrust;
  /** Absent for claims stored before the integrity record existed. */
  integrity?: Integrity;
  /** Absent when the claim has no extra frames (older claims, still-only path, or frames that failed the check). */
  evidenceFrames?: EvidenceFrame[];
}

export type TamperResult = "applied" | "unavailable";

export class ApiError extends Error {
  constructor(
    message: string,
    readonly status?: number,
  ) {
    super(message);
    this.name = "ApiError";
  }
}

const BASE_URL = (process.env.NEXT_PUBLIC_API_URL ?? "http://localhost:8000").replace(/\/+$/, "");
const claimsPath = "/api/v1/claims";

export function claimImageUrl(id: string): string {
  return `${BASE_URL}${claimsPath}/${encodeURIComponent(id)}/image`;
}

export function claimFrameUrl(id: string, index: number): string {
  return `${BASE_URL}${claimsPath}/${encodeURIComponent(id)}/frames/${index}`;
}

type Raw = Record<string, unknown>;

function record(value: unknown, field: string): Raw {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    throw new ApiError(`Malformed response: "${field}" must be an object`);
  }
  return value as Raw;
}

function field<T>(source: Raw, key: string, guard: (v: unknown) => v is T, label: string): T {
  const value = source[key];
  if (!guard(value)) throw new ApiError(`Malformed response: "${key}" must be ${label}`);
  return value;
}

function optional<T>(source: Raw, key: string, guard: (v: unknown) => v is T, label: string): T | undefined {
  return source[key] === undefined || source[key] === null ? undefined : field(source, key, guard, label);
}

const isRecord = (v: unknown): v is Raw => typeof v === "object" && v !== null && !Array.isArray(v);
const isString = (v: unknown): v is string => typeof v === "string";
const isNumber = (v: unknown): v is number => typeof v === "number" && Number.isFinite(v);
const isBoolean = (v: unknown): v is boolean => typeof v === "boolean";
const oneOf =
  <T extends string>(values: readonly T[]) =>
  (v: unknown): v is T =>
    values.includes(v as T);
const nullable =
  <T>(guard: (v: unknown) => v is T) =>
  (v: unknown): v is T | null =>
    v === null || guard(v);

function parseCaptureDiagnostics(signals: Raw): CaptureDiagnostics | undefined {
  const raw = signals.capture_diagnostics;
  if (!isRecord(raw)) return undefined;
  const check = raw.deciding_check;
  const decidingCheck = isRecord(check) && isString(check.id) && isString(check.measured) && isString(check.required)
    ? { id: check.id, measured: check.measured, required: check.required }
    : undefined;
  const number = (key: string) => isNumber(raw[key]) ? raw[key] : undefined;
  const string = (key: string) => isString(raw[key]) ? raw[key] : undefined;
  return {
    decidingCheck,
    assessmentReason: string("assessment_reason"),
    slideMs: number("slide_ms"),
    observedHorizontalPx: number("observed_horizontal_px"),
    compensatedHorizontalPx: number("compensated_horizontal_px"),
    translationPx: number("translation_px"),
    gyroRotationDeg: number("gyro_rotation_deg"),
    roiFitMethod: string("roi_fit_method"),
    roiInliers: number("roi_inliers"),
    residualLimitPx: number("residual_limit_px"),
  };
}

function parseIntegrityStep(input: unknown): IntegrityStep | undefined {
  if (!isRecord(input) || !isString(input.id) || !oneOf(STEP_STATUSES)(input.status)) return undefined;
  return {
    id: input.id,
    status: input.status,
    reason: isString(input.reason) ? input.reason : null,
    detail: isString(input.detail) ? input.detail : null,
  };
}

/** Optional and best-effort: anything malformed yields undefined rather than failing the claim. */
function parseIntegrity(input: unknown): Integrity | undefined {
  if (!isRecord(input) || !isString(input.payload_sha256) || !Array.isArray(input.steps)) return undefined;
  const text = (key: string) => (isString(input[key]) ? input[key] : undefined);
  return {
    hashAlgorithm: text("hash_algorithm"),
    payloadSha256: input.payload_sha256,
    jpegSha256: text("jpeg_sha256"),
    telemetrySha256: text("telemetry_sha256"),
    attestationTrust: oneOf(ATTESTATION_TRUSTS)(input.attestation_trust) ? input.attestation_trust : undefined,
    steps: input.steps.flatMap((step) => parseIntegrityStep(step) ?? []),
  };
}

/** Optional and best-effort, like the integrity record: malformed entries are dropped rather than failing the claim. */
function parseEvidenceFrames(input: unknown): EvidenceFrame[] | undefined {
  if (!Array.isArray(input)) return undefined;
  const frames = input.flatMap((item): EvidenceFrame[] =>
    isRecord(item) && isNumber(item.index) && Number.isInteger(item.index) && item.index >= 1 && isString(item.sha256) &&
    isNumber(item.offset_ms) && item.offset_ms >= 0 && isNumber(item.size_bytes)
      ? [{ index: item.index, sha256: item.sha256, offsetMs: item.offset_ms, sizeBytes: item.size_bytes }]
      : [],
  );
  return frames.length > 0 ? frames.sort((a, b) => a.index - b.index) : undefined;
}

export function parseClaim(input: unknown): Claim {
  const raw = record(input, "claim");
  const signals = record(raw.signals, "signals");
  const device = record(raw.device, "device");
  return {
    id: field(raw, "id", isString, "a string"),
    claimId: field(raw, "claim_id", isString, "a string"),
    captureLabel: optional(raw, "capture_label", oneOf(CAPTURE_LABELS), "a known capture label"),
    verdict: field(raw, "verdict", oneOf(VERDICTS), "a known verdict"),
    signals: {
      spearmanRho: optional(signals, "spearman_rho", isNumber, "a number"),
      roiHomographyResidual: optional(signals, "roi_homography_residual", isNumber, "a number"),
      depthVariance: optional(signals, "depth_variance", isNumber, "a number"),
      roiKeypoints: optional(signals, "roi_keypoints", isNumber, "a number"),
      inferenceBackend: optional(signals, "inference_backend", isString, "a string"),
      latencyMs: optional(signals, "latency_ms", isNumber, "a number"),
      captureDiagnostics: parseCaptureDiagnostics(signals),
    },
    device: {
      model: optional(device, "model", isString, "a string"),
      osVersion: optional(device, "os_version", isString, "a string"),
    },
    receivedAt: field(raw, "received_at_utc", isString, "a string"),
    nonceOk: field(raw, "nonce_ok", isBoolean, "a boolean"),
    signatureValid: field(raw, "signature_valid", isBoolean, "a boolean"),
    verified: field(raw, "verified", isBoolean, "a boolean"),
    reason: field(raw, "reason", oneOf(REASONS), "a known reason"),
    attestation: field(raw, "attestation", oneOf(["present", "absent"] as const), "'present' or 'absent'"),
    attestationSecurityLevel: field(
      raw,
      "attestation_security_level",
      nullable(oneOf(SECURITY_LEVELS)),
      "a known security level or null",
    ),
    attestationChallengeMatch: field(raw, "attestation_challenge_match", nullable(isBoolean), "a boolean or null"),
    payloadSha256: field(raw, "payload_sha256", isString, "a string"),
    tampered: field(raw, "tampered", isBoolean, "a boolean"),
    attestationTrust: oneOf(ATTESTATION_TRUSTS)(raw.attestation_trust) ? raw.attestation_trust : undefined,
    integrity: parseIntegrity(raw.integrity),
    evidenceFrames: parseEvidenceFrames(raw.evidence_frames),
  };
}

export function parseClaims(input: unknown): Claim[] {
  if (!Array.isArray(input)) throw new ApiError("Malformed response: expected a list of claims");
  return input.map(parseClaim);
}

async function send(path: string, init: RequestInit): Promise<Response> {
  try {
    return await fetch(`${BASE_URL}${path}`, init);
  } catch {
    throw new ApiError(`Cannot reach the verifier at ${BASE_URL}`);
  }
}

export async function fetchClaims(signal?: AbortSignal): Promise<Claim[]> {
  const response = await send(claimsPath, { signal, cache: "no-store" });
  if (!response.ok) throw new ApiError(`Verifier returned HTTP ${response.status}`, response.status);
  return parseClaims(await response.json());
}

/** Demo-only: flips one byte of the stored telemetry, then the backend re-verifies. */
export async function tamperClaim(id: string): Promise<TamperResult> {
  const response = await send(`${claimsPath}/${encodeURIComponent(id)}/tamper`, { method: "POST" });
  if (response.status === 404) return "unavailable";
  if (response.status === 409) throw new ApiError("This claim was already tampered; one use per claim", 409);
  if (!response.ok) throw new ApiError(`Tamper request failed with HTTP ${response.status}`, response.status);
  return "applied";
}
