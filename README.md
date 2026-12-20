# VIXION

**Phone-side capture integrity for merchant claim review.**

VIXION combines a guided Android camera sweep, motion sensors and hardware-backed signing with a verifier and merchant review console. It helps a reviewer assess whether a capture is consistent with a three-dimensional scene or may be a recapture of a screen or print. The merchant makes the claim decision.

Built for the iQOO Builders Cup India, Round 2, FinTech & Commerce track. The prototype has been tested on a Moto G86 Power 5G.

## Live prototype

- [Merchant review console](https://vixion.buildsbyshashank.tech)
- [Verifier API documentation](https://vixion-backend.onrender.com/docs)
- [Verifier OpenAPI schema](https://vixion-backend.onrender.com/openapi.json)
- [Source repository](https://github.com/shashankbindal/VXION)

The console requires a reviewer account. If the deployment offers a demo account, use it only with demo data. Availability and account configuration depend on the deployment.

## How the prototype works

1. **Capture.** The Android app guides the user through a sideways sweep. CameraX frames and gyroscope measurements are processed on the phone. Raw sweep video stays on the device during the normal claim flow.
2. **Analyze.** The app tracks image features, compensates for camera rotation using the gyro and fits a planar homography. Residual motion and quality gates provide evidence about scene depth. An optional Depth Anything V2 Small model can downgrade a geometry pass.
3. **Sign and submit.** The verifier supplies a fresh, single-use challenge. The phone signs the capture record with a fresh Android Keystore P-256 key, including a keyframe, canonical telemetry and hashes for any additional evidence frames.
4. **Verify.** The backend checks the challenge, signature, signed-field binding, key attestation and evidence-frame hashes. The stored verification results describe what was checked and whether trust could be established.
5. **Review.** The merchant console presents a dashboard, claim filters, verification details, an evidence timeline, a frame gallery and review actions. The reviewer records the next step.

![VIXION technical approach](assets/vixion-technical-approach.gif)

```mermaid
flowchart LR
    A[Android phone<br/>CameraX + gyroscope] --> B[On-device geometry<br/>and quality gates]
    B --> C[Capture verdict]
    N[Verifier challenge] --> D[Android Keystore<br/>P-256 signature]
    C --> D
    D --> E[Verifier API<br/>nonce, signature, attestation,<br/>field and frame hash checks]
    E --> F[(SQLite claim store)]
    F --> G[Merchant console<br/>dashboard, timeline, frames]
    G --> H[Human review]
```

Capture outcomes include **capture checks passed**, **recapture suspected**, **insufficient evidence** and a **standard review** accessibility path. A passed capture does not approve a refund or prove that the item, damage or claim is genuine.

## Codebase

| Directory | Purpose | Main technologies |
| --- | --- | --- |
| [`android-app/`](android-app/) | Guided capture, geometry, signing, upload and developer clip recorder | Kotlin, Jetpack Compose, CameraX, OpenCV, ONNX Runtime |
| [`backend-verifier/`](backend-verifier/) | Challenges, verification, authentication, claim storage and review API | Python, FastAPI, SQLite |
| [`merchant-console/`](merchant-console/) | Dashboard and merchant review workflow | Next.js, React, TypeScript |
| [`feasibility-spike/`](feasibility-spike/) | Offline geometry experiments, dataset evaluation and calibration | Python, OpenCV, NumPy, ONNX Runtime |
| [`contracts/`](contracts/) | Shared schemas, calibration data and cross-language test vectors | JSON and CSV |
| [`scripts/`](scripts/) | Local development and LAN service scripts | PowerShell |

## Run locally

The commands below use PowerShell on Windows. Run the backend and console in separate terminals. Python 3.12 or newer, Node.js, JDK 17 or newer and Android SDK platform 36 are needed for the relevant components.

### 1. Backend verifier

```powershell
cd backend-verifier
python -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install -r requirements.txt
python -m app.users bootstrap --out .demo-login.txt
python -m uvicorn app.main:create_app --factory --host 127.0.0.1 --port 8011
```

`bootstrap` creates an initial admin only when no user exists. It writes a generated password to the ignored `.demo-login.txt` file. Use an existing account if the database already contains users. For configuration and API details, see the [backend README](backend-verifier/README.md).

### 2. Merchant console

```powershell
cd merchant-console
npm install
$env:NEXT_PUBLIC_API_URL = 'http://127.0.0.1:8011'
npm run dev
```

Open [http://localhost:3000](http://localhost:3000) and sign in with the account created above. The console proxies `/api/v1` requests to the configured verifier. For another backend, set `NEXT_PUBLIC_API_URL` before starting the console.

### 3. Android app

Install Android SDK platform 36 and build-tools 36, connect an Android device with USB debugging enabled, and run:

```powershell
cd android-app
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat downloadDepthModel
.\gradlew.bat assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

The model download is approximately 99 MB. Set the verifier address in the app's settings to an address reachable from the phone. `localhost` on the phone refers to the phone itself. See the [Android README](android-app/README.md) for build, device and recorder details. The developer clip recorder intentionally saves video and gyro data locally for calibration, separately from the normal claim flow.

## Tests

Run these from their respective directories:

```powershell
# backend-verifier
python -m pytest -q

# merchant-console
npm test
npm run typecheck

# android-app
.\gradlew.bat testDebugUnitTest

# feasibility-spike
python -m pip install -e '.[test]'
python -m pytest -q
```

## Validation and limits

In a small set of 16 offline clips, observed homography residuals were approximately **3–36 px for real items** and **0.5–1.4 px for screen replays**. These are observed ranges, not an accuracy estimate. The dataset covers one phone and one replay screen, and thresholds remain preliminary. Results can vary with motion, lighting, texture, device behavior and flat real objects.

The verifier validates the signed evidence and device-provided result. It does not independently recompute the on-device geometry verdict. Device attestation must be interpreted according to the verification status shown for each claim. Broader device testing, print and leakage cases, real-world calibration and integration with merchant systems remain future work.

## Configuration and demo data

Keep passwords, environment files, databases, captured clips and signing material out of source control. The backend supports environment configuration for database location, CORS, attestation roots, initial admin and demo access. Demo mode can expose a demo reviewer's credentials on the sign-in page and enables demo-only behavior. Use it only in an isolated evaluation environment with disposable credentials and no real customer data.

The tracked Render configuration is in [`backend-verifier/render.yaml`](backend-verifier/render.yaml). Set secrets in the deployment provider's private environment settings, not in the repository.
