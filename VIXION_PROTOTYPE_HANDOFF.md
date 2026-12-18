# VIXION prototype handoff

## Use case

A customer submits evidence for a return or refund. VIXION asks for a sideways capture to check whether the motion and depth of the scene are consistent. The phone signs the keyframe and assessment against a one-time server challenge. The merchant sees the capture result and verification status, then routes the claim for ordinary review, a retry, or human review. A still-only path supports customers who cannot perform the sweep.

## What changed

| Area | Change |
| --- | --- |
| Motion guide | The start and finish guide uses median horizontal motion after subtracting gyro rotation. The minimum slide is 3 s and the cap is 8 s. After the minimum, a 60 px movement target finishes the sweep automatically. Manual finish is also available. The app stops promptly if the surviving tracks can no longer meet the existing coverage checks. |
| Homography | The app keeps the primary derotated RANSAC fit when it passes. If it fails, the app tries forward and reverse fits in camera image coordinates. A recovery fit must pass the same checks, retain at least the original forward inlier support, and use the same symmetric residual over every surviving correspondence. The camera rotation projection rejects rays turned behind the camera. |
| Capture diagnostics | Android signs the device’s deciding check, measured values, limits, slide duration, observed and compensated movement, rotation angle, fit method, and inlier count where available. An unfittable model has its own reason. Camera-analysis errors return the customer to capture with an error message. |
| Merchant console | Verified new claims show signed capture diagnostics alongside the verdict. Older claims remain readable. Developer labels are tags. The still-only review and demo tamper flows are available. |
| Offline evaluator | Python mirrors guided motion, fit recovery, the motion violation check, and the sane-border leakage rule. Older extraction rows remain readable. Re-extract recorded clips before comparing the new evaluator with earlier runs. |
| Signing and IDs | Each sweep gets a fresh timestamped ID. Developer mode offers a one-attempt override and signed labels. The result screen shows the submitted claim ID. Shared signing vectors cover both the original payload and an optional diagnostics payload. |

The residual limit remains 100 px for the 480 × 640 analysis frame. The inlier, projection, coverage, motion, depth, and fusion decision thresholds were retained. These operating points are **uncalibrated**.

## What the phone actually showed

For claim `CLM-20261218-122501-6abf11eb40a244f0b1be87754e7d33e9`, the verifier reported a valid signature, matching nonce challenge, and `TRUSTED_ENVIRONMENT` attestation metadata. The recorded verdict was `INSUFFICIENT_EVIDENCE`.

The phone measured a 6.0 s slide with 178 surviving ROI tracks across all four quadrants. The model had only 19 forward inliers, a 146.53 px residual, and a minimum homogeneous corner ratio of −2.08. The mapping crossed infinity within the item box. The app stopped before depth inference. The original tracks and fit matrix are unavailable, so the reason RANSAC chose that model remains unknown.

## Run the local demo

1. Keep the Moto and laptop on the same network. In VIXION, set **Verifier base URL** to `http://10.165.159.142:8011`. Open the [merchant console](http://10.165.159.142:3000) on the laptop.
2. Use a well-lit, textured 3-D item with visible depth. Enable **Developer mode** and choose `real`. Leave the claim ID override blank.
3. Tap **Start sweep** and hold still until prompted. Move the whole phone sideways with the lens facing the same direction. Follow the movement ring and hold still when it fills. Tap **Finish sweep** if you finish manually.
4. Tap **Sign and send to verifier**. Open the same claim in the console. Show the actual outcome, verification status, signed keyframe, developer label, and signed diagnostics.
5. For the second case, capture a photo of the item displayed on a screen with the `screen_replay` label. Explain the verdict the phone returns. An abstention routes the claim to review.
6. To demonstrate accessibility, choose **Switch to standard review** on the capture screen and sign the still. The console displays **Standard review requested**. For the demo-only integrity check, use **Tamper 1 byte and re-verify** on a fresh throwaway demo submission and show the signature failure.

The capture verdict describes the evidence for review. The merchant remains responsible for the refund decision.

## Verification

- Android `testDebugUnitTest` and `assembleDebug` passed. 140 JUnit tests passed. The debug APK was installed with `adb install -r` on the Moto G86, and the app launched.
- Feasibility spike `pytest` passed with 75 tests. The tests include guarded recovery, rotation cancellation, live motion, and background leakage. The test suite’s scenes are synthetic.
- Backend verifier `pytest` passed with 56 tests. The Kotlin-generated diagnostics payload verified end to end in the test suite. The running backend kept its existing database and configuration.
- Merchant console `npm test` passed with 27 tests, and `npm run build` passed. The restarted console and verifier both returned HTTP 200 from the LAN address. The served console bundle contains the diagnostics panel.

## Live verification on the updated Moto build

Both new uploads verified, carried the signed diagnostics, and completed ONNX CPU inference. Both used the primary derotated fit.

| Developer label | Claim ID | Capture verdict | Residual | Depth rank correlation | Gyro rotation |
| --- | --- | --- | ---: | ---: | ---: |
| `real` | `CLM-20261218-124359-b2fc1dda1b3847a2988708dc4431e7be` | Capture checks passed | 4.6411 px | 0.6189 | 38.8610° |
| `screen_replay` | `CLM-20261218-124437-07c39ad0c2b742a5a3bf7256bf48a918` | Capture checks passed | 3.4686 px | 0.6736 | 42.4665° |

The replay-labeled capture is one observed false accept. Its score was about 0.626 against the 0.60 pass threshold. Its ROI residual was above the 1.0 px ceiling for the planar-region background shortcut. The live uploads demonstrate the signed pipeline and successful scoring. Reliable replay separation remains open. The gyro measured substantial rotation in both sweeps. These two captures do not establish how much rotation contributed to the false accept.

## Calibration v1 (PRELIMINARY)

Constants and provenance live in [contracts/calibration_v1.json](contracts/calibration_v1.json). Android `FusionConfig` defaults and Python `vixion_spike.scoring` defaults are both asserted against it. Tuned on 8 calibration clips only, then evaluated once on 8 held-out test clips (4 real, 4 replay), recorded on one Moto G86 against one laptop IPS screen.

| Preset | w1 | r_sat | tau_low | tau_high | Test FAR | Legit pass | Uncertain | Latency median / p95 (laptop CPU) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Geometry-only (Android default) | 0.0 | 4.0 | 0.4845 | 0.6274 | 0/4 | 4/4 | 12.5% | 374 / 499 ms |
| Geometry + depth veto (`FusionConfig.WITH_DEPTH_VETO`, debug build with `-PvixionDepthVeto=true`) | 0.0 | 4.0 | 0.4845 | 0.6274 | 0/4 | 4/4 | 12.5% | 531 / 766 ms (laptop CPU, depth run on every clip) |
| Geometry + depth (`FusionConfig.WITH_DEPTH`) | 0.8 | 8.0 | 0.2811 | 0.4936 | 0/4 | 3/4 | 12.5% | 518 / 646 ms |

The geometry-only default now also carries the low-relief gate (a suspicion needs at least 40.3 px of lateral translation): it turned one held-out replay (25.9 px) from a flag into an abstention, which is where the 12.5% comes from; with the gate off the figures are 0/4, 4/4, 0%. The depth veto only downgrades a geometry pass and changed no held-out verdict. The background-leakage gate now runs in every configuration. The app now scores geometry only: `useDepth` is false, so no ONNX inference runs at sweep time and `spearman_rho` / `depth_variance` are reported as null with `inference_backend` `NONE`. The flat-scene abstention and the leakage shortcut belong to the depth path and do not run. The result screen shows the fused score against `tau_low` / `tau_high`, and the developer label in developer mode. All other gates stay retained and uncalibrated.

Caveats: 4 + 4 test clips are too few for any rate with a confidence interval. The same laptop screen is in both splits. The background-leakage case is unexercised. There are no sanity (flat legitimate item) clips, so legitimate flat items may be misread. Phone latency has not been measured. No live sweep has been run with this build yet.

`scripts/serve-lan.ps1` detects the Wi-Fi IPv4, rebuilds the console with it and restarts the backend and console. Build the phone default with `gradlew assembleDebug -PvixionVerifierUrl=http://<ip>:8011`, or edit **Verifier base URL** in the app (it persists).

## Remaining validation

- Collect controlled real and replay pairs with the phone kept facing one direction, plus rotation-only and static-hold clips. Follow [the recording guide](feasibility-spike/RECORDING_GUIDE.md) before publishing any replay detection rate. The synthetic tests verify software behaviour.
- The current deployment is a LAN prototype. Attestation verifies the supplied chain and challenge. Google trust-root anchoring, production authentication, and public deployment remain future work.
