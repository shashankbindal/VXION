# VIXION (VeriScene v2) — Session Context & Handoff

**Workspace:** `E:\VIXION` (local directory, not yet initialized as a Git repo)  
**Target:** iQOO Builders Cup India — Round 2 (FinTech & Commerce track)  
**Rubric:** Technical merit & feasibility (35), Innovation (20), Business viability (20), Phone readiness (15), Presentation (10). No fake/invented metrics allowed; all thresholds must remain marked `UNCALIBRATED` until tuned on real phone clips.  
**Test Device:** Moto G86 Power 5G (`adb` serial `ZA22349SFR`), connected via USB debugging. Stock camera has no toggle to disable video stabilization.

---

## 1. Repository Structure & Verified Status

| Folder | Stack | Current Status | Tests Passing |
| :--- | :--- | :--- | :--- |
| `backend-verifier/` | FastAPI 0.143, Uvicorn 0.40, Pydantic 2.12.5, Cryptography 46.0.3, stdlib `sqlite3`, `Dockerfile` | Built; verified live against Moto G86 | 47 pytest |
| `merchant-console/` | Next.js 16.5 (App Router), React 19, strict TS, plain CSS, inline SVG gauges | Built & aligned to live backend contract | 23 Vitest |
| `feasibility-spike/` | Python, OpenCV, ONNX Runtime (`depth-anything-v2-small`, ~99 MB, Apache-2.0) | Synced to Android 4:3 geometry; synthetic data only | 43 pytest |
| `android-app/` | Kotlin 2.5, AGP 9.5.3, Gradle 9.9.4, Compose M3, CameraX 1.7.0, OpenCV 5.1.0, ONNX Runtime 1.32.0 | Built (`app-debug.apk`, ~333 MB) & installed on Moto G86 | 115 JUnit |
| `contracts/` | Shared golden JSON/CSV vectors | Proves Kotlin ↔ Python parity (JSON, ECDSA, geometry, recorder) | Verified by both |

### Build & Environment Quirks
* **Java / Gradle:** Android Studio's bundled JBR is broken. Use **JDK 25 from PATH** and set `JAVA_TOOL_OPTIONS=-Djava.net.preferIPv4Stack=true` (IPv6 fails on Gradle downloads).
* **Regenerating contracts:** `gradlew testDebugUnitTest -PregenerateContracts=true`
* **Port 8000:** Occupied by an unrelated process on this laptop. Backend runs on **port 8011**.
* **Local Wi-Fi Hosting (used for phone testing):**
  * Backend: `http://10.165.159.142:8011` (`VIXION_DEMO=1`, temp SQLite DB in `$TEMP/vixion_dev.db`)
  * Console: `http://10.165.159.142:3000` (built with `NEXT_PUBLIC_API_URL=http://10.165.159.142:8011`)

---

## 2. Key Technical Contracts & Decisions

* **Backend API (`/api/v1`):**
  * `POST /challenge` → `{claim_id, nonce (64 hex), expires_at_utc}` (300 s TTL, single-use, bound to `claim_id`).
  * `POST /verify` → validates nonce, cert chain (leaf P-256), Android Key Attestation (`1.3.6.1.4.1.11129.2.1.17`), ECDSA signature, and exact match between top-level fields (`claim_id`, `nonce`, `verdict`, `signals`, `device`, `schema_version`) and signed `telemetry`. Returns `ClaimRecord` with per-submission `id` (separate from `claim_id`), `received_at_utc`, typed `reason`, `attestation_security_level`, `attestation_challenge_match`, `tampered`, `payload_sha256`.
  * `GET /claims`, `GET /claims/{id}`, `GET /claims/{id}/image`, `POST /claims/{id}/tamper` (mounted only when `VIXION_DEMO=1`).
* **Signing Format:** `h = SHA-256(JPEG || canonical_json(telemetry))`. Android signs the 32-byte `h` using `SHA256withECDSA` (DER) with a fresh per-claim Keystore alias (`vixion_claim_<uuid>`, deleted after signing). Attestation challenge is the hex-decoded 32-byte nonce.
* **Shared Geometry & Depth Pipeline (Android + Python synced):**
  * Analysis frame: **4:3 portrait `480×640`** (full sensor). Extractor refuses 16:9 clips.
  * Tracking: 300 Shi-Tomasi corners each in centered `0.5×0.5` ROI and border; LK window 21, 3 levels, forward-backward `< 1 px`; RANSAC homography at `2 px` on derotated points.
  * Depth: `252×336` (14 px grid, OpenCV area resize), 2–98 percentile normalization with `0.25·|median|` floor, bilinear sampling, `flatDepthVariance = 0.01`.
  * Sweep timing: `0.5 s` warm-up → motion trigger at `2%` frame width (`~10 px`, 5 s timeout) → `3.0 s` sweep window.
* **Moto G86 Hardware Fixes Already Applied:**
  * Depth backend: switched default from XNNPACK (crashed on 5 `Resize` ops) to `ONNX_CPU` (4 threads).
  * Camera preview: switched to `COMPATIBLE` (TextureView) to fix black preview.
  * Permissions & FPS: added `HIGH_SAMPLING_RATE_SENSORS`; added 30 fps fallback (phone caps preview+still+analysis at 30 fps; measured `28.8 fps`).
  * Stabilization: requested EIS/OIS OFF in both live `SweepCamera` and developer `ClipRecorder` (which records 4:3 `1440×1080` MP4 + gyro CSV + `camera_info.json` up to 5 s, saved to `/sdcard/Android/data/com.vixion/files/clips/`).
  * Diagnostics: `ResultScreen` shows red `"Stopped at: <gate>"` + per-gate table (`GateReport.kt`); `adb logcat -s VIXION` logs one summary line per sweep.

---

## 3. Live Moto G86 Test Results (Before Crash)

Two live sweeps reached the laptop backend and verified end-to-end (valid ECDSA, fresh nonce, `TRUSTED_ENVIRONMENT` attestation, matching challenge, `618–717 ms` latency):

| Metric | Claim `CLM-2026-38FE` | Claim `202` (hand-typed) |
| :--- | :--- | :--- |
| Verdict | `CAPTURE_CHECKS_PASSED` | `CAPTURE_CHECKS_PASSED` |
| ROI Homography Residual | `25.8 px` | **`2776.9 px` (BUG: impossible on 480×640 frame)** |
| Spearman $\rho$ | `0.68` | `0.90` |
| ROI Keypoints / Depth Var | `280` / `0.016` | `113` / `0.046` |

---

## 4. Last Failed Claude Agent (Interrupted Mid-Run)

* **Agent:** `Fix residual gate, claim ids, labels` (model: `claude-opus-5-5`)
* **Failure:** Terminated early with `HTTP 429 rate_limit` (5-hour usage limit reached).
* **Warning:** Because it died mid-execution, **inspect recently modified files in `E:\VIXION` first** to ensure no partial/broken edits were left behind.

### Exact Tasks Assigned to That Agent (Still Incomplete)
1. **Impossible Residual Sanity Gate (`2776.9 px` bug):**
   * The fusion score clips residuals at `r_sat`, so a blown-up homography fit (`2776.9 px` on a `480×640` frame) currently counts as maximum 3D evidence and passes.
   * Add a sanity gate in both Android (`FusionConfig.kt`, `FusionEngine.kt`, `GateReport.kt`) and Python (`vixion_spike/scoring.py`) so physically impossible residuals abstain as `INSUFFICIENT_EVIDENCE` and display the failing gate + measured value.
   * Investigate why the homography fit diverged on the phone (e.g., gyro correction or degenerate point config) and fix if it is a real bug.
   * Add unit tests covering the `2776.9 px` case on both sides.
2. **Auto-Generate Unique Claim IDs:**
   * The app currently reuses a static Claim ID (`202` was hand-typed to work around it).
   * Auto-generate a fresh unique Claim ID for every sweep, keep manual override in developer mode only, and display the actually sent Claim ID on `ResultScreen`.
3. **Developer Ground-Truth Labels:**
   * In developer mode only, add a selector before a sweep: `real`, `screen_replay`, `print_replay`, `flat_legit`, or `unlabeled`.
   * Include the label inside the signed telemetry and show it as a small tag in `merchant-console` (do **not** show a "matches ground truth" verdict).
4. **Verification & Deployment:**
   * Run all 4 test suites (Android JUnit, backend pytest, spike pytest, console Vitest).
   * Restart local backend/console if modified, rebuild `app-debug.apk`, and install via `adb install -r`.

---

## 5. Remaining Open Items (After the 3 Fixes Above)

1. **Screen-Replay Sanity Test:** Run a live sweep of a laptop screen showing an item (with real desk objects around it) tagged `screen_replay` to verify the pipeline separates real vs. replay.
2. **Phase 0 Calibration (Real Clips):** Record 20 clips (10 real, 10 replay) + 2 sanity clips (rotation-only, static-hold) in Recorder mode, check the stabilization warning banner on Moto G86, pull via `adb pull`, and run `extract_flow_depth.py --camera-info` + `evaluate_ablation.py` to calibrate all placeholder thresholds.
3. **Python/Android Scoring Parity:** Add Android's background-leakage rule and `>40%` gate-violation abstention rule to `feasibility-spike/vixion_spike/scoring.py`.
4. **Public Hosting:** Deploy `backend-verifier` (e.g., Render using existing `Dockerfile`) and `merchant-console` (Vercel) for judges; update app default URL and backend CORS.
5. **Known Documented Limits:** Backend does not anchor attestation chains to Google roots and does not recompute the verdict server-side.