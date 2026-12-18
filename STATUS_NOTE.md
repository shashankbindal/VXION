# VIXION status note

**Track:** FinTech and Commerce, iQOO Builders Cup India, Round 2
**As of:** 2026-12-18
**Test phone:** Moto G86 Power 5G (one phone, one room)

## What VIXION does

A customer submitting evidence for a return or refund slides the phone sideways over the item. The app checks whether the scene has real 3D parallax, as opposed to a screen or a print. The phone signs the keyframe and the result against a one-time server challenge. A merchant console shows the verdict and the signature status. A capture verdict supports an ordinary review. It never approves a refund or confirms fraud.

## What works (tested on the phone)

| Area | Status |
| --- | --- |
| Signed upload | Verified end to end: valid ECDSA signature, fresh nonce, hardware attestation (`TRUSTED_ENVIRONMENT`), matching challenge |
| Tamper check | A 1-byte change to the telemetry is detected on the backend (demo-only endpoint) |
| Guided sweep | Live coaching, timed sweep window, accessible fallback to standard review |
| Merchant console | Verdict, signature and attestation status, signed diagnostics, developer label tag |
| Recorder (developer mode) | Records 4:3 video plus gyro CSV with stabilization off (confirmed by the phone); used to collect all clips below |

Automated tests pass in all four modules (Android, backend, console, Python spike). Test scenes there are synthetic, so they verify software behaviour only.

## Detection results (measured, preliminary)

16 real recorded clips of 4 items: 8 for calibration and 8 held out. Thresholds were tuned on the calibration clips only.

| Configuration | False accepts | Legit pass rate | Uncertain | Median / p95 latency (laptop CPU) |
| --- | --- | --- | --- | --- |
| Geometry only (ROI homography residual) | 0 of 4 replays | 4 of 4 real | 12.5% (1 short replay sweep, 3 of 4 replays flagged) | 374 / 499 ms |
| Geometry + depth veto (depth can only downgrade a pass) | 0 of 4 replays | 4 of 4 real | 12.5% | 531 / 766 ms (depth on every clip; the app runs it only after a geometry pass) |
| Geometry + Depth Anything V2 Small | 0 of 4 replays | 3 of 4 real | 12.5% | 518 / 646 ms |

On the held-out clips, real items had a residual of 3.3–24.0 px and replays 0.5–1.2 px. Depth as a score term added latency and no benefit here, so the app runs geometry-only by default and skips the depth model. The veto changed no held-out verdict because no replay passed geometry. The low-relief gate turns the replay recorded with the shortest sweep (25.9 px) from a flag into an abstention.

## Limits

- Only 4 real and 4 replay held-out clips. Zero false accepts out of 4 allows a true false-accept rate well above zero.
- Every replay used the same laptop screen, which appears in both splits.
- Not yet tested: rotation-only and static-hold rejection, a second screen, printed photos, and the background-leakage case (a screen surrounded by real 3D objects).
- The lowest real clips (3.1 and 3.3 px, low-relief items) sit near the replays. A flat real item could land in the uncertain band.
- An earlier live replay sweep passed when the phone was rotated heavily (about 42°). Live sweeps with the current build and calibration have not been run yet.
- Phone latency, battery and thermal behaviour are unmeasured.
- The verifier checks the supplied certificate chain and challenge. It is not anchored to Google's attestation roots. The server verifies the device's reported verdict and does not recompute it.
- The current deployment is a LAN prototype and is not publicly hosted.

## Remaining plan

1. Record sanity clips, a second screen, leakage clips and a few low-relief real items.
2. Run live real and replay sweeps on the phone and compare them with the calibration.
3. Recalibrate, then re-evaluate on a held-out set.
4. Profile battery, heat and latency on the phone.
5. Record the 90-second demo: a real pass, a replay catch, an abstention and the tamper failure.

## Questions for review

1. Present the detection rate as preliminary, or lead with the signed-capture workflow?
2. Which demo case matters most to judges?
3. Spend the remaining time on more clips, phone profiling or the pitch?
4. Is public hosting required, or is a live LAN demo acceptable?

## Repository layout

| Folder | Purpose |
| --- | --- |
| `android-app/` | Kotlin and Jetpack Compose app: capture, geometry, signing, developer recorder |
| `backend-verifier/` | FastAPI verifier: challenge, signature and attestation checks |
| `merchant-console/` | Next.js merchant review console |
| `feasibility-spike/` | Python extractor, evaluator and calibration |
| `contracts/` | Shared test vectors and `calibration_v1.json` |
| `scripts/` | `serve-lan.ps1` starts the backend and console on the local network |

Third-party components: OpenCV, ONNX Runtime, Depth Anything V2 Small (Apache-2.0), CameraX.
