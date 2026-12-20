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

export const ROLES = ["admin", "reviewer"] as const;
export type Role = (typeof ROLES)[number];

export const REVIEW_DECISIONS = ["PROCEED_ORDINARY_CHECKS", "REQUEST_RETRY", "STANDARD_REVIEW", "ESCALATE"] as const;
export type ReviewDecision = (typeof REVIEW_DECISIONS)[number];

export const REVIEW_STATUSES = ["NEW", "IN_REVIEW", "DECIDED"] as const;
export type ReviewStatus = (typeof REVIEW_STATUSES)[number];

export const MAX_NOTE_LENGTH = 500;
export const MIN_PASSWORD_LENGTH = 10;

export interface User {
  id: string;
  email: string;
  displayName: string;
  role: Role;
  active: boolean;
  createdAt: string;
}

/** One entry of a claim's append-only audit trail: what a person chose to do next, never a ruling on the claim. */
export interface Review {
  id: number;
  decision: ReviewDecision;
  note: string;
  reviewerName: string;
  createdAt: string;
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
  /** Backends from before reviews existed omit it; treated as NEW. */
  reviewStatus: ReviewStatus;
  latestReview?: Review;
}

export type TamperResult = "applied" | "unavailable";

export class ApiError extends Error {
  constructor(
    message: string,
    readonly status?: number,
    /** The backend's stable machine-readable reason, for example INVALID_CREDENTIALS. */
    readonly reason?: string,
  ) {
    super(message);
    this.name = "ApiError";
  }
}

const BASE_URL = "";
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
    reviewStatus: oneOf(REVIEW_STATUSES)(raw.review_status) ? raw.review_status : "NEW",
    latestReview: raw.latest_review === null || raw.latest_review === undefined ? undefined : parseReview(raw.latest_review),
  };
}

export function parseReview(input: unknown): Review {
  const raw = record(input, "review");
  return {
    id: field(raw, "id", isNumber, "a number"),
    decision: field(raw, "decision", oneOf(REVIEW_DECISIONS), "a known decision"),
    note: field(raw, "note", isString, "a string"),
    reviewerName: field(raw, "reviewer_name", isString, "a string"),
    createdAt: field(raw, "created_at_utc", isString, "a string"),
  };
}

export function parseUser(input: unknown): User {
  const raw = record(input, "user");
  return {
    id: field(raw, "id", isString, "a string"),
    email: field(raw, "email", isString, "a string"),
    displayName: field(raw, "display_name", isString, "a string"),
    role: field(raw, "role", oneOf(ROLES), "a known role"),
    active: field(raw, "active", isBoolean, "a boolean"),
    createdAt: field(raw, "created_at_utc", isString, "a string"),
  };
}

function parseList<T>(input: unknown, parse: (item: unknown) => T, what: string): T[] {
  if (!Array.isArray(input)) throw new ApiError(`Malformed response: expected a list of ${what}`);
  return input.map(parse);
}

export function parseClaims(input: unknown): Claim[] {
  return parseList(input, parseClaim, "claims");
}

// --- transport: cookie session + CSRF header; this file is the only one that knows about either ---

const CSRF_HEADER = { "X-Requested-With": "vixion-console" };

let onSessionEnded: (() => void) | null = null;

/** Called when an authenticated request is answered 401 (the session expired or was ended elsewhere). */
export function setSessionEndedHandler(handler: (() => void) | null): void {
  onSessionEnded = handler;
}

interface CallOptions {
  method?: "GET" | "POST" | "PATCH";
  body?: unknown;
  signal?: AbortSignal;
  /** False for calls where a 401 is an expected answer (checking for a session, signing in). */
  expectSession?: boolean;
}

async function call(path: string, { method = "GET", body, signal, expectSession = true }: CallOptions = {}): Promise<Response> {
  const init: RequestInit = { method, signal, cache: "no-store", credentials: "include" };
  // Only state-changing requests carry the custom header, so reads stay simple CORS requests.
  if (method !== "GET") {
    init.headers = body === undefined ? CSRF_HEADER : { ...CSRF_HEADER, "Content-Type": "application/json" };
    if (body !== undefined) init.body = JSON.stringify(body);
  }
  let response: Response;
  try {
    response = await fetch(`${BASE_URL}${path}`, init);
  } catch {
    throw new ApiError(`Cannot reach the verifier`);
  }
  if (response.status === 401 && expectSession) onSessionEnded?.();
  return response;
}

async function problem(response: Response, fallback: string): Promise<ApiError> {
  if (response.status === 401) return new ApiError("Your session has ended. Sign in again.", 401, "NOT_AUTHENTICATED");
  let detail: unknown;
  let reason: unknown;
  try {
    const body: unknown = await response.json();
    if (isRecord(body)) ({ detail, reason } = body);
  } catch {
    // No JSON body: use the fallback text.
  }
  return new ApiError(isString(detail) ? detail : fallback, response.status, isString(reason) ? reason : undefined);
}

async function json(response: Response, fallback: string): Promise<unknown> {
  if (!response.ok) throw await problem(response, fallback);
  return response.json();
}

export async function fetchClaims(signal?: AbortSignal): Promise<Claim[]> {
  const response = await call(`${claimsPath}?limit=500`, { signal });
  return parseClaims(await json(response, `Verifier returned HTTP ${response.status}`));
}

/** Demo-only, admin-only: flips one byte of the stored telemetry, then the backend re-verifies. */
export async function tamperClaim(id: string): Promise<TamperResult> {
  const response = await call(`${claimsPath}/${encodeURIComponent(id)}/tamper`, { method: "POST" });
  if (response.status === 404) return "unavailable";
  if (response.status === 409) throw new ApiError("This claim was already tampered; one use per claim", 409);
  if (!response.ok) throw await problem(response, `Tamper request failed with HTTP ${response.status}`);
  return "applied";
}

export async function fetchReviews(claimId: string, signal?: AbortSignal): Promise<Review[]> {
  const response = await call(`${claimsPath}/${encodeURIComponent(claimId)}/reviews`, { signal });
  return parseList(await json(response, "The audit trail could not be loaded"), parseReview, "reviews");
}

export async function addReview(claimId: string, decision: ReviewDecision, note: string): Promise<Review> {
  const response = await call(`${claimsPath}/${encodeURIComponent(claimId)}/reviews`, { method: "POST", body: { decision, note } });
  return parseReview(await json(response, "The decision could not be saved"));
}

// --- session ---

/** The signed-in user, or null when there is no valid session. */
export async function fetchMe(signal?: AbortSignal): Promise<User | null> {
  const response = await call("/api/v1/auth/me", { signal, expectSession: false });
  if (response.status === 401) return null;
  return parseUser(await json(response, `Verifier returned HTTP ${response.status}`));
}

export interface DemoLogin {
  email: string;
  password: string;
  note: string;
}

/** The public demo account, or null when the backend is not in demo mode (404), is unreachable or answers oddly. Never throws. */
export async function fetchDemoLogin(signal?: AbortSignal): Promise<DemoLogin | null> {
  try {
    const response = await call("/api/v1/auth/demo", { signal, expectSession: false });
    if (response.status !== 200) return null;
    const raw: unknown = await response.json();
    if (!isRecord(raw) || !isString(raw.email) || !isString(raw.password) || !isString(raw.note) || !raw.email || !raw.password) return null;
    return { email: raw.email, password: raw.password, note: raw.note };
  } catch {
    return null;
  }
}

export async function login(email: string, password: string): Promise<User> {
  const response = await call("/api/v1/auth/login", { method: "POST", body: { email, password }, expectSession: false });
  if (response.status === 401) throw new ApiError("The email or password is not correct.", 401, "INVALID_CREDENTIALS");
  if (response.status === 429) {
    const wait = Number(response.headers?.get("Retry-After"));
    const when = Number.isFinite(wait) && wait > 0 ? ` Try again in ${wait} seconds.` : " Try again later.";
    throw new ApiError(`Too many sign-in attempts.${when}`, 429, "RATE_LIMITED");
  }
  return parseUser(await json(response, `Sign-in failed with HTTP ${response.status}`));
}

export async function logout(): Promise<void> {
  const response = await call("/api/v1/auth/logout", { method: "POST", expectSession: false });
  if (!response.ok && response.status !== 401) throw await problem(response, "Sign-out failed");
}

// --- team (admin) ---

export async function fetchUsers(signal?: AbortSignal): Promise<User[]> {
  const response = await call("/api/v1/users", { signal });
  return parseList(await json(response, "The team list could not be loaded"), parseUser, "users");
}

export interface NewUser {
  email: string;
  displayName: string;
  role: Role;
  password: string;
}

export async function createUser(user: NewUser): Promise<User> {
  const body = { email: user.email, display_name: user.displayName, role: user.role, password: user.password };
  const response = await call("/api/v1/users", { method: "POST", body });
  if (response.status === 422) throw new ApiError(`Check the email address and name. The password needs at least ${MIN_PASSWORD_LENGTH} characters.`, 422);
  return parseUser(await json(response, "The user could not be created"));
}

export async function updateUser(id: string, change: { active?: boolean; password?: string }): Promise<User> {
  const response = await call(`/api/v1/users/${encodeURIComponent(id)}`, { method: "PATCH", body: change });
  if (response.status === 422) throw new ApiError(`The change was not accepted. A password needs at least ${MIN_PASSWORD_LENGTH} characters.`, 422);
  return parseUser(await json(response, "The user could not be updated"));
}
