# VIXION — Round 2 Engineering & Agent Handoff Specification

**Project Name:** VIXION (*"The camera should do more than take the picture."*)  
**Event:** iQOO Builders Cup – India Edition (Shortlisted for **Round 2**)  
**Track:** FinTech and Commerce  
**Builder:** Shashank Bindal (B.Tech IT, RGIPT)  
**Target Stack:** Kotlin / Jetpack Compose, CameraX, OpenCV Android, ONNX Runtime Mobile (`Depth Anything V2 Small`), Android Keystore, Python (Feasibility & Eval), FastAPI (Backend Verifier), React/Next.js (1-Page Merchant Review Console).

---

## 1. Mission & Round 2 Judging Alignment

VIXION is an offline-first Android capture module and merchant verification workflow designed to detect **screen-replay and printed-photo refund fraud** on standard Android phones (no dedicated LiDAR/ToF depth sensor assumed).

**Round 2 Rubric Priorities (100 Points Total):**
* **Technical Merit & Feasibility (35 pts):** Working geometry + ONNX depth pipeline, real server-nonce Keystore signing, and an honest held-out ablation (Geometry-only vs. Geometry + Depth).
* **Innovation (20 pts):** Depth-sensor-free 3D consistency check + Center-ROI anti-background-leakage defense.
* **Business Viability (20 pts):** 1-page Merchant Review Console + selective-trigger economics (acknowledging base-rate sensitivity).
* **Phone Readiness (15 pts):** Real-time sensor-gated sweep UI (rejects wrist twists/blur live), pre-warmed ONNX session, low thermal/battery footprint.
* **Presentation Video (10 pts):** Clean 90-second demo showing 3 live cases (`PASSED`, `RECAPTURE SUSPECTED`, `INSUFFICIENT EVIDENCE`) + 1-byte tamper failure.

---

## 2. Strict Scope Boundaries (In Scope vs. Cut)

### In Scope for Round 2
1. **Focused First Use Case:** Stationary, textured household items inside a merchant damage-claim flow.
2. **Sensor-Gated Lateral Sweep (1.5–3s):** `CameraX` 60 FPS frames + synchronized `SensorManager` gyroscope readings with live UI feedback (*"Slide sideways — don't tilt"*, *"Move slower"*).
3. **Center-ROI Anti-Background-Leakage:** Compute optical flow and depth correlation strictly inside a marked **claimed-item ROI box** so a laptop screen surrounded by real 3D desk objects cannot fool the parallax check.
4. **On-Device Processing:** OpenCV sparse optical flow + gyro rotation cancellation + RANSAC planar homography + `Depth Anything V2 Small` (ONNX Runtime Mobile, pre-warmed at startup).
5. **Three-State Calibrated Output + Accessible Fallback:**
   * `CAPTURE CHECKS PASSED` (proceed to ordinary claim checks; *not* automatic refund approval)
   * `INSUFFICIENT EVIDENCE` (retry or human review)
   * `RECAPTURE SUSPECTED` (retry or human review; *no* automatic fraud accusation)
   * `ACCESSIBLE_FALLBACK` (1-tap alternative for users who cannot perform the motion gesture)
6. **Hardware Provenance & Backend Verification:** Server-issued single-use `nonce` + `claim_id` bound into an Android Keystore ECDSA signature, verified by a minimal FastAPI backend and displayed in a 1-page Merchant Review Console.
7. **Reproducible Evaluation:** 20-capture feasibility pilot followed by a held-out, device/scene-split dataset with measured FAR, legitimate pass rate, uncertain rate, latency, and ablation table.

### Explicitly Out of Scope (Do Not Build in Round 2)
* Optional screen/print artifact classifier *(add only if the geometry + depth ablation proves a clear blind spot and clean training data exists)*.
* Experimental flash-diff or `Camera2` focus-sweep.
* Full C2PA certificate-authority integration.
* Defending against physically staged real-world damage or physical 3D replicas/dioramas (explicitly documented as out of scope).

---

## 3. Recommended Monorepo Structure

```text
vixion/
├── feasibility-spike/          # Phase 0: Python 20-capture physics validation
│   ├── extract_flow_depth.py   # OpenCV optical flow + RANSAC + Depth Anything V2 ONNX
│   ├── evaluate_ablation.py    # Computes FAR, FRR, Uncertain, ROC/ablation tables
│   └── data/                   # Locally stored captures (gitignored)
├── android-app/                # Phase 1 & 2: Kotlin / Jetpack Compose Android app
│   ├── app/src/main/java/com/vixion/
│   │   ├── capture/            # CameraX + SensorManager + live quality/gyro gates
│   │   ├── geometry/           # OpenCV JNI / SDK optical flow + gyro cancellation + RANSAC
│   │   ├── depth/              # ONNX Runtime Mobile (Depth Anything V2 Small, pre-warmed)
│   │   ├── fusion/             # Spearman correlation + flat-scene gate + 3-state classifier
│   │   ├── crypto/             # Android Keystore ECDSA signing + Key Attestation
│   │   └── ui/                 # Guided Sweep UI, Accessible Fallback, Judge Debug View
├── backend-verifier/           # Phase 3: FastAPI challenge-nonce & signature verifier
│   ├── main.py                 # /api/v1/challenge, /api/v1/verify, /api/v1/claims
│   └── crypto_verify.py        # ECDSA signature + nonce freshness + payload hash check
└── merchant-console/           # Phase 3: 1-page React/Next.js Merchant Review Console
    └── src/                    # Claim list, signature badge, Depth vs. Parallax visual
```

---

## 4. Core Mathematical & Algorithmic Specifications

### 4.1 Gyroscope-Compensated Optical Flow (Inside Claimed-Item ROI)
Pure wrist rotation shifts all pixels identically regardless of depth and produces zero 3D parallax. Given camera intrinsics $\mathbf{K}$ and integrated gyroscope rotation $\mathbf{R}_{t \to t+1} \in SO(3)$ between frames $I_t$ and $I_{t+1}$, the rotational homography is:

$$\mathbf{H}_{\text{rot}} = \mathbf{K} \mathbf{R}_{t \to t+1} \mathbf{K}^{-1}$$

For each tracked feature $\mathbf{u}_i = (u_i, v_i, 1)^T$ inside the center ROI, subtract rotational flow $\mathbf{f}_i^{\text{rot}}$ from observed optical flow $\mathbf{f}_i^{\text{obs}}$ to isolate translational parallax flow $\mathbf{f}_i^{\text{trans}}$:

$$\mathbf{f}_i^{\text{rot}} = \pi\left(\mathbf{H}_{\text{rot}} \mathbf{u}_i\right) - \mathbf{u}_i, \qquad \mathbf{f}_i^{\text{trans}} = \mathbf{f}_i^{\text{obs}} - \mathbf{f}_i^{\text{rot}}$$

where $\pi([x, y, z]^T) = [x/z, y/z]^T$. The physical relative inverse-depth proxy is $D_{\text{phys}}(i) \propto \Vert \mathbf{f}_i^{\text{trans}} \Vert_2$.

### 4.2 RANSAC Planar Homography Residual (ROI & Outer-Border Contrast)
Fit a single 2D projective homography $\mathbf{H}_{\Pi}$ via RANSAC to tracked features inside the ROI and compute the mean symmetric transfer residual:

$$r_H^{\text{ROI}} = \frac{1}{M} \sum_{i=1}^{M} \left\Vert \pi\left(\mathbf{H}_{\Pi} \mathbf{u}_i^{(0)}\right) - \mathbf{u}_i^{(N)} \right\Vert_2$$

* **Flat screen or print inside ROI:** $r_H^{\text{ROI}} \approx 0$.
* **Real 3D object inside ROI:** $r_H^{\text{ROI}} \gg 0$.
* **Anti-Background-Leakage Check (Optional Feature):** Compute $r_H^{\text{border}}$ outside the ROI. High $r_H^{\text{border}}$ paired with near-zero $r_H^{\text{ROI}}$ flags a flat screen sitting on a real 3D desk.

### 4.3 Perceived vs. Physical Structure Correlation
Run `Depth Anything V2 Small` (ONNX) once on keyframe $I_0$ to obtain relative inverse-depth map $D_{\text{AI}}(u, v)$. Sample $D_{\text{AI}}$ at the $M$ tracked ROI keypoints to form $\mathbf{d}_{\text{AI}}$ and compute the scale-invariant **Spearman rank correlation** against $\mathbf{d}_{\text{phys}}$:

$$\rho_s = 1 - \frac{6 \sum_{i=1}^{M} \left(\operatorname{rank}(d_{\text{AI}, i}) - \operatorname{rank}(d_{\text{phys}, i})\right)^2}{M(M^2 - 1)} \in [-1, 1]$$

### 4.4 Quality Gate, Flat-Scene Abstention & Fusion Rule
Before scoring, enforce hard quality gates:
1. Minimum tracked ROI keypoints $M \ge M_{\min}$ (e.g., 30) and spatial coverage across ROI quadrants.
2. Minimum lateral translation (reject pure rotation / static holds).
3. **Flat-scene check:** If $\operatorname{Var}(\mathbf{d}_{\text{AI}}) < \epsilon_{\text{flat}}$, abstain immediately and return `INSUFFICIENT EVIDENCE` (prevents correlating noise against noise on legitimately flat items).

For valid captures, compute the calibrated score $S = w_1 \rho_s + w_2 \tilde{r}_H^{\text{ROI}}$ (with $w_1, w_2 \ge 0$, $w_1 + w_2 = 1$ tuned strictly on the calibration split):

$$\text{Verdict}(S) = \begin{cases} \text{CAPTURE CHECKS PASSED} & \text{if } S \ge \tau_{\text{high}} \\ \text{RECAPTURE SUSPECTED} & \text{if } S \le \tau_{\text{low}} \\ \text{INSUFFICIENT EVIDENCE} & \text{otherwise} \end{cases}$$

---

## 5. API & Cryptographic Provenance Contracts

### 5.1 Step 1 — Request Challenge Nonce (`POST /api/v1/challenge`)
```json
// Request
{ "claim_id": "CLM-2026-8841", "order_value_inr": 2500 }

// Response
{
  "claim_id": "CLM-2026-8841",
  "nonce": "b7f9c2a1e4d0... (32-byte hex)",
  "expires_at_utc": "2026-12-19T10:05:00Z"
}
```

### 5.2 Step 2 — On-Device Signing (Android Keystore)
Compute the canonical payload hash over the keyframe JPEG and versioned assessment JSON:

$$h = \operatorname{SHA-256}\left(\text{JPEG\_bytes} \,\Vert\, \text{canonical\_JSON}(\text{telemetry})\right)$$

Sign $h$ using an **Android Keystore** hardware-backed ECDSA (`SHA256withECDSA`, P-256) key with Key Attestation certificate chain attached.

### 5.3 Step 3 — Direct SDK Upload (`POST /api/v1/verify`)
```json
{
  "schema_version": "1.0.0",
  "claim_id": "CLM-2026-8841",
  "nonce": "b7f9c2a1e4d0...",
  "verdict": "CAPTURE_CHECKS_PASSED",
  "signals": {
    "spearman_rho": 0.74,
    "roi_homography_residual": 4.82,
    "depth_variance": 0.19,
    "roi_keypoints": 64,
    "inference_backend": "ONNX_CPU",
    "latency_ms": 620
  },
  "device": { "model": "Android Test Device", "os_version": "15" },
  "signature_b64": "...",
  "attestation_cert_chain_b64": ["..."]
}
```
Backend verifies: (1) `nonce` matches active unexpired challenge for `claim_id`, (2) `SHA-256(JPEG || telemetry)` matches, and (3) ECDSA signature validates against the public key in the certificate chain.

---

## 6. Phased Engineering Assignment for Agent Execution

### Phase 0: 20-Capture Feasibility Spike (Python — Go/No-Go Gate)
* **Task:** Write `extract_flow_depth.py` to process 20 short sideways-sweep clips (10 real textured household items + 10 laptop/phone screen replays, including oblique angles and real desk backgrounds).
* **Deliverable:** Scatter plot / summary table of $r_H^{\text{ROI}}$ and $\rho_s$ for real vs. replay. Confirm separation before locking Android fusion constants.

### Phase 1: Android Guided Capture & Geometry Baseline
* **Task:** Build Kotlin/Compose app with `CameraX` preview + center ROI overlay + `SensorManager` gyroscope stream.
* **Live Gates:** Add real-time gyro angular-velocity warning (*"Slide sideways — don't tilt"*) and Laplacian blur check.
* **Geometry:** Integrate OpenCV optical flow + gyro rotation cancellation + RANSAC homography inside the ROI.
* **Accessible Fallback:** Add a 1-tap *"Can't perform motion sweep? Switch to standard review"* button that logs `ACCESSIBLE_FALLBACK`.

### Phase 2: ONNX Depth Integration & Calibrated Fusion Gate
* **Task:** Integrate `Depth Anything V2 Small` via ONNX Runtime Mobile. Pre-warm the session on app launch (background coroutine) so first capture does not stall.
* **Fusion:** Implement Spearman rank correlation $\rho_s$, flat-scene variance gate $\epsilon_{\text{flat}}$, and 3-state verdict logic.
* **Debug View:** Add a toggleable **Judge Debug View** displaying keyframe, depth heatmap, ROI optical-flow vectors, $r_H^{\text{ROI}}$, $\rho_s$, and latency/memory stats.

### Phase 3: Hardware Provenance, Backend Verifier & Merchant Console
* **Task:** Implement Android Keystore ECDSA signing + challenge-nonce binding.
* **Backend:** Build FastAPI `/challenge`, `/verify`, and `/claims` endpoints with 1-byte tamper-test support.
* **Frontend:** Build a clean 1-page React/Next.js **Merchant Review Console** showing uploaded claims, cryptographic verification badge, 3-state verdict, and side-by-side keyframe + depth/parallax breakdown.

### Phase 4: Held-Out Evaluation, Profiling & Demo Video
* **Dataset:** Collect ~60–150 captures split strictly **by device and by scene** (real textured items, unseen OLED/IPS screen replays, printed photos, legitimate flat items, and screens surrounded by real 3D desk objects).
* **Ablation Table (Populate with Real Measurements Only):**

| Configuration | FAR (Replays Passed) | Legitimate Pass Rate | Uncertain Rate | Median / p95 Latency (ms) |
| :--- | :--- | :--- | :--- | :--- |
| Geometry Only ($r_H^{\text{ROI}}$) | *TBD* | *TBD* | *TBD* | *TBD* |
| Geometry + `Depth Anything V2` | *TBD* | *TBD* | *TBD* | *TBD* |

* **90-Second Demo Script:**
  1. Real textured household item $\rightarrow$ `CAPTURE CHECKS PASSED` + verified in Merchant Console.
  2. Laptop screen replay of that same item (surrounded by real desk) $\rightarrow$ `RECAPTURE SUSPECTED`.
  3. Legitimately flat/blurry shot (or Accessible Fallback) $\rightarrow$ `INSUFFICIENT EVIDENCE`.
  4. Flip 1 byte in telemetry JSON on backend verifier $\rightarrow$ Signature Verification **FAILED**.

---

## 7. Strict Rules for Collaborating AI Agents

1. **Never fabricate metrics or hardcode verdicts.** Every FAR, pass rate, latency, and thermal number must come from actual runs on recorded captures.
2. **Release hardware resources immediately.** Stop 60 FPS frame analysis and free temporary bitmaps the moment the 1.5–3s sweep ends (critical for HackTracker thermal/battery scoring).
3. **Preserve honest product framing.** Never label `CAPTURE CHECKS PASSED` as "Auto-Approved Refund" and never label `RECAPTURE SUSPECTED` as "Fraud Confirmed."
4. **Credit third-party libraries and models cleanly** (`OpenCV`, `ONNX Runtime`, `Depth Anything V2`, `CameraX`) with license awareness.