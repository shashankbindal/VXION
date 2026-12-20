# VIXION Backend Verifier

FastAPI service that issues single-use challenge nonces and verifies device-signed capture
payloads: nonce binding, ECDSA P-256 signature over the payload hash, and (when present)
the Android Key Attestation extension. Persistence is stdlib `sqlite3`.

## Run

```bash
pip install -r requirements.txt
VIXION_DEMO=1 python -m uvicorn app.main:app --port 8000   # omit VIXION_DEMO for production-like mode
python -m pytest -q
```

Environment (prefix `VIXION_`): `DEMO` (default off), `DB_PATH` (default `data/vixion.db`),
`CORS_ORIGINS` (default `["http://localhost:3000"]`), `CHALLENGE_TTL_SECONDS` (default 300),
`ATTESTATION_ROOTS_PATH` (PEM file of Google's Android attestation roots; unset = attestation is `UNANCHORED`),
`MAX_BODY_BYTES` (default 12 MiB, else 413), `RATE_LIMIT_REQUESTS` / `RATE_LIMIT_WINDOW_SECONDS`
(default 60 POSTs per 60 s per client IP, else 429; 0 disables).
Regenerate the contract snapshot: `curl localhost:8000/openapi.json | python -m json.tool > openapi.json`
(a test fails if it drifts; `json.dumps(app.openapi(), indent=4)` gives the same). Interactive docs: `/docs`.

## Signing contract (Android must match exactly)

1. `telemetry` = JSON object the device signs. It MUST contain `schema_version`, `claim_id`, `nonce`,
   `verdict`, `signals` and `device` equal to the top-level fields of the same names (the server rejects
   a mismatch with `TELEMETRY_MISMATCH`, so the stored and displayed fields cannot differ from what was signed).
   Optional `capture_label` (developer-mode ground truth from debug builds: `real`, `screen_replay`,
   `print_replay`, `flat_legit`, `unlabeled`): when the request carries it, the signed telemetry must carry the
   same value; when absent, the telemetry must not have the key. Normal-flow claims omit it entirely.
   Optional `evidence_frames` (up to 3 extra JPEGs from the same sweep): the telemetry carries
   `[{"sha256": "<lowercase hex of the JPEG>", "offset_ms": <int >= 0 after the keyframe>}, ...]` and the request
   carries the same frames, in the same order, as `evidence_frames_jpeg_b64`. Absent on both sides for older claims
   (their signed bytes are unchanged). Each frame must be a JPEG of at most 512 KiB (else 422). The app sends its 480x640
   analysis frames, so they show less detail than a photo.
2. `canonical(telemetry)` = `json.dumps(sort_keys, separators=(",",":"), ensure_ascii=False)` as UTF-8.
   Floats are written as Python `repr`, ints as Python `int` text; golden vectors both sides assert
   live in `../contracts/canonical_vectors.json` (Kotlin: `CanonicalJson`).
3. `h = SHA-256(JPEG_bytes || canonical(telemetry))` (32 bytes).
4. Signature = `Signature.getInstance("SHA256withECDSA")`, `update(h)`, `sign()` -> DER, with the
   Keystore P-256 key (the 32-byte `h` is the signed message, per spec section 5.2).
5. Optionally set the Key Attestation challenge to the nonce (raw 32 bytes or its hex string).

## API (`/api/v1`)

Device routes (`/challenge`, `/verify`) are **unauthenticated by design**: the single-use nonce, the ECDSA signature and the
attestation chain already protect them, and the phone has no merchant account. Every other route needs a signed-in user.
There is **no per-merchant tenancy yet**: every signed-in user sees every claim.

| Endpoint | Access | Purpose |
| --- | --- | --- |
| `POST /challenge` | device | `{claim_id, order_value_inr}` -> `{claim_id, nonce, expires_at_utc}`. 32-byte hex nonce, 5 min TTL, bound to `claim_id`. |
| `POST /verify` | device | Verify a submission; always returns a stored `ClaimRecord` (HTTP 200) unless the body is malformed (422). |
| `POST /auth/login` | public (CSRF header) | `{email, password}` -> `UserRecord`; sets the session cookie. Wrong email or password is always the same 401 `INVALID_CREDENTIALS`. |
| `POST /auth/logout` | CSRF header | Deletes the session server-side and clears the cookie (204). |
| `GET /auth/me` | any user | The signed-in `UserRecord`, or 401. |
| `GET /users`, `POST /users` | admin | List users; create one (`{email, display_name, role: admin\|reviewer, password}`, password at least 10 characters). |
| `PATCH /users/{id}` | admin | `{active?: bool, password?: str}`: deactivate/reactivate and/or reset the password; both end that user's sessions. You cannot deactivate yourself or the last active admin (409). |
| `GET /claims?limit=100` | any user | List `ClaimRecord`s, newest first. |
| `GET /claims/{id}` | any user | One `ClaimRecord` (`id` is the submission id, not `claim_id`). |
| `GET /claims/{id}/image` | any user | Stored keyframe, `image/jpeg`. |
| `GET /claims/{id}/frames/{n}` | any user | Extra evidence frame `n` (1 to 3), `image/jpeg`; 404 if absent. Only frames whose bytes matched the signed hashes are stored. |
| `POST /claims/{id}/reviews` | any user | `{decision, note?}` with `decision` one of `PROCEED_ORDINARY_CHECKS`, `REQUEST_RETRY`, `STANDARD_REVIEW`, `ESCALATE` and `note` up to 500 characters. Appends to the audit trail (201). It never changes the verdict. |
| `GET /claims/{id}/reviews` | any user | Audit trail, newest first, with reviewer name and time. |
| `GET /auth/demo` | none, **DEMO ONLY** | Returns `{email, password, note}` of the demo reviewer so the console can show it on the sign-in page. 404 unless `VIXION_DEMO=1` and both `VIXION_DEMO_LOGIN_EMAIL` and `VIXION_DEMO_LOGIN_PASSWORD` are set. |
| `POST /claims/{id}/tamper` | any signed-in user, **DEMO ONLY** | Mounted only when `VIXION_DEMO=1` (404 otherwise); in demo mode the demo reviewer can use it too. Flips one stored telemetry byte and re-verifies; the record then shows `signature_valid=false`. One use per claim (409 after). |

### Sign-in and sessions

- Passwords: `hashlib.scrypt` with a fresh 16-byte salt per user; the cost parameters are stored in the hash string
  (`scrypt$n$r$p$salt$hash`), so the cost (`VIXION_SCRYPT_N`, default 32768) can be raised later. Minimum length 10. Comparison is constant time.
- Session: a random opaque token in an `HttpOnly`, `SameSite=Lax` cookie (`Secure` when the request is https); only its SHA-256 is stored.
  Lifetime 8 hours (`VIXION_SESSION_TTL_SECONDS`). Logout, deactivation and password reset delete the user's sessions.
  No token is ever placed in a URL or in script-readable storage.
- CSRF: every state-changing request (including login and logout) must send `X-Requested-With: vixion-console` and, when it has a body,
  `Content-Type: application/json`; otherwise 403 `CSRF_REJECTED`. CORS allows credentials only for the origins in `VIXION_CORS_ORIGINS`.
- Login throttle (in memory, per process): after 5 failures for one email (20 for one client IP) within 15 minutes the key is refused
  with 429 `RATE_LIMITED` and `Retry-After`; each further failure doubles the wait (30 s, 60 s, ...). A success clears only the email counter.
- `ClaimRecord` gains `review_status` (`NEW` none yet, `IN_REVIEW` latest is `STANDARD_REVIEW` or `ESCALATE`, `DECIDED` latest is
  `PROCEED_ORDINARY_CHECKS` or `REQUEST_RETRY`) and `latest_review`. Review rows are append-only (the database refuses UPDATE and DELETE).
- Existing databases gain the `users`, `sessions` and `review_decisions` tables on start-up (`CREATE TABLE IF NOT EXISTS`); nothing to migrate.

### First user

There is no default account. Create the first admin from the `backend-verifier` directory:

```bash
python -m app.users create --email you@example.com --name "Your Name" --role admin   # prompts for the password, or set VIXION_USER_PASSWORD
python -m app.users bootstrap --out .demo-login.txt   # only when no user exists: random password written to that file, never printed
```

`scripts/serve-lan.ps1` runs `bootstrap` and writes `backend-verifier/.demo-login.txt` (gitignored). Open that file for the sign-in.

For a deployment without shell access, set `VIXION_BOOTSTRAP_ADMIN_EMAIL` and
`VIXION_BOOTSTRAP_ADMIN_PASSWORD` in the service's private environment settings. On startup, the backend creates this admin
only when no admin exists; it never resets an existing admin's password. The seed can also add an admin if a demo reviewer
already exists. After confirming sign-in, remove both environment variables. The user remains in the persistent database.
If only one value is set, startup fails explicitly. Never put the password in the Blueprint YAML or source control.

### Demo account (demo only)

> **Warning:** `GET /auth/demo` publishes a password to anyone who can reach the server, and demo tamper lets any signed-in
> user corrupt a claim. Both exist for demonstrations only. Never set `VIXION_DEMO`, `VIXION_DEMO_LOGIN_EMAIL` or
> `VIXION_DEMO_LOGIN_PASSWORD` on a real deployment, and never reuse a real password.

With `VIXION_DEMO=1` plus `VIXION_DEMO_LOGIN_EMAIL` and `VIXION_DEMO_LOGIN_PASSWORD` (min 10 characters, never committed), the
app creates (or refreshes: password reset, re-activated) a separate `reviewer` account on every start, and the console
sign-in page shows it. `python -m app.users demo-user` does the same from the command line and is idempotent. It refuses to
touch an existing admin. `scripts/serve-lan.ps1` generates a random password into `backend-verifier/.demo-login.txt` (gitignored).
The Render Blueprint leaves demo mode disabled by default. Enable it only for a public demo with synthetic data; anyone can
read the demo credentials and all signed-in users can view every claim.

### `POST /verify` request

```json
{
  "schema_version": "1.0.0",
  "claim_id": "CLM-2026-8841",
  "nonce": "<64 hex chars from /challenge>",
  "verdict": "CAPTURE_CHECKS_PASSED",
  "signals": { "spearman_rho": 0.74, "roi_homography_residual": 4.82, "...": "..." },
  "device": { "model": "Android Test Device", "os_version": "15" },
  "telemetry": { "capture_label": "screen_replay", "claim_id": "...", "nonce": "...", "verdict": "...", "signals": {}, "...": "..." },
  "keyframe_jpeg_b64": "<base64 JPEG, max 8 MiB>",
  "signature_b64": "<base64 DER ECDSA signature>",
  "attestation_cert_chain_b64": ["<base64 DER leaf>", "<base64 DER issuer>", "..."],
  "capture_label": "screen_replay",
  "evidence_frames_jpeg_b64": ["<optional base64 JPEG, max 512 KiB, up to 3>"]
}
```

(`capture_label` is optional and only sent by debug builds in developer mode.) Every sweep in the app gets a fresh
`claim_id` (`CLM-yyyyMMdd-HHmmss-<uuid>`), because each nonce is bound to one claim id.

`verdict` is one of `CAPTURE_CHECKS_PASSED`, `RECAPTURE_SUSPECTED`, `INSUFFICIENT_EVIDENCE`,
`ACCESSIBLE_FALLBACK`. It is reported by the device; the server verifies it was signed, it does not recompute it.

### `ClaimRecord` response

`id, claim_id, nonce, schema_version, verdict, signals, device, received_at_utc, nonce_ok,
signature_valid, verified, reason, attestation, attestation_security_level,
attestation_challenge_match, payload_sha256, tampered, image_url, capture_label, evidence_frames`

- `evidence_frames` (optional, null when there are none or their check failed): `[{index (1-based), url, sha256, offset_ms,
  size_bytes}]`. The integrity step `EVIDENCE_FRAMES` is `PASSED` when every uploaded frame's SHA-256 equals the signed
  one, `SKIPPED` when there are none, and `FAILED` with reason `TELEMETRY_MISMATCH` otherwise (wrong count, a different
  hash, malformed signed entries, or frames uploaded that were never signed). Frames of a failed check are not stored.
- `capture_label` is the developer-mode label authenticated by the telemetry signature. It is `null`
  when omitted or unverified. The console displays it as a developer label.

- `signals.capture_diagnostics` is optional and signed with the rest of the telemetry. Updated sweep clients provide
  the device’s deciding check and its measured and required values, slide duration, observed and gyro-compensated
  motion, fit method, and inlier count when available. Older clients and the still-only path can omit it.
- `attestation_trust` (optional, `TRUSTED | UNANCHORED | SOFTWARE_ONLY | UNTRUSTED | ABSENT`, null for claims stored
  before it existed). `TRUSTED` only when the chain is anchored to a configured root, within validity, the challenge
  matches the nonce and the key is hardware-backed. `UNANCHORED` means present and consistent but no roots are
  configured, so nothing was proven about Google. `ABSENT`: no attestation extension. `UNTRUSTED`: unusable chain,
  not anchored to the configured roots, or wrong challenge.
- `integrity` (optional, null for older claims): `{hash_algorithm, payload_sha256 (h), jpeg_sha256,
  telemetry_sha256, attestation_trust, steps[]}`; each step is `{id, status: PASSED|FAILED|WARNING|SKIPPED,
  reason|null, detail|null}` in evaluation order: `NONCE_ISSUED, NONCE_CLAIM_BOUND, NONCE_UNUSED, NONCE_FRESH,
  CERT_CHAIN, ATTESTATION_ANCHOR, ATTESTATION_CHALLENGE, ATTESTATION_SECURITY_LEVEL, SIGNATURE, TELEMETRY_BINDING, EVIDENCE_FRAMES`.
  The first FAILED step supplies `reason`. A later nonce step is `SKIPPED` after the first nonce failure.
  `TELEMETRY_BINDING` detail names the unsigned fields (for example `device`, `schema_version`) that differ from the
  signed telemetry. `h` is always computed server-side from what arrived, so a changed JPEG or telemetry shows up as a
  failed `SIGNATURE` step (the server cannot tell a forged signature from altered bytes).
- `verified` is true only when `reason == "OK"`.
- `reason` (first failing check, in this order): `NONCE_UNKNOWN`, `NONCE_CLAIM_MISMATCH`,
  `NONCE_EXPIRED`, `NONCE_REUSED`, `CERT_CHAIN_INVALID`, `ATTESTATION_CHALLENGE_MISMATCH`,
  `SIGNATURE_INVALID`, `TELEMETRY_MISMATCH`, else `OK`.
- `attestation` is `present` only if the leaf certificate carries OID `1.3.6.1.4.1.11129.2.1.17`;
  then `attestation_security_level` (`SOFTWARE | TRUSTED_ENVIRONMENT | STRONGBOX`) and
  `attestation_challenge_match` (nonce equality) are filled. Otherwise `absent` and both are `null`.
- With roots configured, a chain that does not lead to a pinned root (or has an expired certificate or a non-CA
  issuer) fails as `CERT_CHAIN_INVALID` (the `ATTESTATION_ANCHOR` step says why); `signature_valid` is still reported.
  Without roots the reason set is unchanged and the demo path keeps working.
- Non-claim rejections share `{"detail": ..., "reason": ...}`: 422 `MALFORMED_REQUEST`, 413 `REQUEST_TOO_LARGE`,
  429 `RATE_LIMITED` (with `Retry-After`).
- A nonce is consumed by the first submission that presents it with the right `claim_id` while
  unexpired; a wrong-`claim_id` attempt does not burn it.

## Honest limits

Without `ATTESTATION_ROOTS_PATH` the chain is only checked for internal consistency (each cert issued by the next,
leaf is P-256) and reported `UNANCHORED`: the signature then proves the payload was signed by the key in the
submitted chain, not that the chain is a genuine hardware-backed Android chain. Roots are never fetched at runtime;
get them from Google's attestation documentation and save them as PEM. Even when anchored, revocation (Google's
attestation status list) and attestation fields beyond security level and challenge (verified boot state, OS patch
level, key purpose) are not evaluated. The device-reported verdict is verified as signed, not recomputed. Rate
limiting is in-memory per process and keyed on the socket peer address.
