# VIXION Android app

Kotlin / Jetpack Compose capture module: sensor-gated sideways sweep, gyro-compensated optical flow (OpenCV), Depth Anything V2 Small on ONNX Runtime, pure-Kotlin fusion, Keystore-signed upload to the backend verifier.

## Build

Requirements: JDK 17+ (25 works), Android SDK with platform 36 and build-tools 36.

```
set ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk
gradlew downloadDepthModel      # ~99 MB ONNX into app/src/main/assets (git-ignored); the app shows an error without it
gradlew assembleDebug           # app/build/outputs/apk/debug/app-debug.apk (~330 MB with the model and OpenCV)
gradlew testDebugUnitTest
```

If Java cannot reach `services.gradle.org` (IPv6 timeouts), set `JAVA_TOOL_OPTIONS=-Djava.net.preferIPv4Stack=true`.

Compose, lifecycle and core-ktx are pinned to the newest releases that compile against platform 36 (their successors need compileSdk 37); see `gradle/libs.versions.toml`.

## Packages (`com.vixion`)

| Package | Role |
| --- | --- |
| `capture` | CameraX 60 fps analysis, gyro stream, live gates (tilt, too fast, blur) |
| `geometry` | LK flow in the centre ROI, gyro rotation cancellation, RANSAC homography residual |
| `depth` | ONNX session pre-warmed at app start, preprocessing, backend reporting |
| `fusion` | Pure Kotlin: Spearman, quality and flat-scene gates, 3-state verdict. All constants live in `FusionConfig`; the fusion constants are PRELIMINARY calibration v1 (contracts/calibration_v1.json), geometry-only by default (`useDepth` false), all other gates are retained and uncalibrated |
| `crypto` | Canonical JSON, payload hash, Keystore EC P-256 signing with attestation challenge = nonce |
| `net` | `POST /api/v1/challenge`, `POST /api/v1/verify` over `HttpURLConnection` |
| `recorder` | Developer-only calibration clip recorder (below) |
| `ui` | Compose screens, Judge Debug View, credits |

Signing contract: `h = SHA-256(JPEG || canonical_json(telemetry))`, signature = `SHA256withECDSA(h)` (the 32-byte digest is the signed message). Canonical JSON = sorted keys, `,`/`:` separators, UTF-8, non-ASCII unescaped, floats rounded to 4 decimals and written as Python `repr` (byte-identical to the verifier). Attestation challenge = hex-decoded nonce bytes.

Cross-module golden files live in `../contracts/` and are asserted by `ContractVectorsTest` / `RecorderContractTest` here and by the Python tests in `backend-verifier` and `feasibility-spike`. After an intended format change, rewrite them from Kotlin with `gradlew testDebugUnitTest -PregenerateContracts=true` and re-run the Python suites.

Geometry, depth normalisation and fusion gates mirror `feasibility-spike` (`PORTING_NOTES.md`): 300 Shi-Tomasi corners per region, 2 px RANSAC, all-track residual on derotated keyframe points with guarded recovery from image-plane fits, ROI box (0.25, 0.25, 0.5, 0.5), 2-98 percentile depth normalisation with bilinear sampling, all four ROI quadrants with >= 5 points, translation >= 0.02 x frame width, guided 3–8 s slide after the motion trigger, with automatic finish at 60 px of median gyro-compensated horizontal motion and manual **Finish sweep** available after 3 s. All pixel values live in one frame, `geometry/AnalysisFrame`: **480x640 portrait, 4:3, full sensor**. The analysis stream is resampled to it (INTER_AREA) and a non-4:3 stream aborts the sweep; the recorder writes 4:3 video that the spike resamples to the same size. Depth Anything V2 runs at 252x336 (aspect kept, patch multiple of 14, OpenCV INTER_AREA) in both implementations. `GeometryContractTest` writes `contracts/analysis_geometry.json`; `GeometryVectorsTest` replays the spike's `contracts/geometry_vectors.json`.

Depth backend: ONNX Runtime CPU EP with 4 threads. XNNPACK is opt-in only (`DepthBackend.XNNPACK`): it fails session creation on this model's `align_corners` bilinear `Resize` ops (observed on a moto g86 power). `BackendFallback` tries backends in order on any exception and the reported `inference_backend` is the one that actually ran.

Keystore: every claim generates its key under a fresh random alias (`vixion_claim_<uuid>`) and deletes it after signing, also when signing fails.

## Recorder mode (calibration data for the Python spike)

1. On the capture screen switch on **Developer mode**, then **Open clip recorder**.
2. Pick `real`/`replay`, `calibration`/`test`, enter scene and device/screen name, tap **Record**. One tap starts up to 12 s of 4:3 (1440x1080 where supported) 30 fps MP4 and the raw gyro CSV together; exposure/white balance/focus are locked on the frame centre first. A red warning appears if the camera returns a non-4:3 video (the Python extractor refuses those clips).
3. Stabilization: electronic and optical stabilization are requested OFF through Camera2 interop and the values the camera really applies are read back from every capture result. The screen shows a red warning if either is still on, and a second one if the bound camera does not look like the main 1x rear camera. Both are also written to `camera_info.json`.
4. Sanity clips (rotation-only, static) go to `sanity_manifest.csv`, never to `manifest.csv`.

Output folder: `Android/data/com.vixion/files/clips/` containing `real_01.mp4`, `real_01.csv`, `manifest.csv`, `sanity_manifest.csv`, `camera_info.json`.

Gyro/video alignment: gyro timestamps are `SensorEvent.timestamp` (SystemClock.elapsedRealtimeNanos domain). CameraX reports `VideoRecordEvent.Start` without a frame time, so the app reads elapsedRealtimeNanos in that callback. When `SENSOR_INFO_TIMESTAMP_SOURCE` is REALTIME, per-frame `SENSOR_TIMESTAMP` values share that clock and the origin snaps to the first frame at or after one frame period before the Start callback; otherwise the Start callback time is used (less precise). `camera_info.json` records which method each clip used. Residual error is up to about one frame (33 ms) and is unmeasured; the rotation-only sanity clip is the check.

Live gates in recorder mode: only the gyro tilt gate runs (there is no image-analysis stream, to keep 1080p recording clean). Blur and speed are not measured while recording.
