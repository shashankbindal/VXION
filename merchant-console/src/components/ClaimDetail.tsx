"use client";

import { useState } from "react";
import { type Claim, claimImageUrl } from "@/lib/api";
import { reasonText, verdictCopy, verification } from "@/lib/verdict";
import { Chip } from "./Chip";
import { Gauge } from "./Gauge";

interface ClaimDetailProps {
  claim: Claim;
  tamperAvailable: boolean;
  tamperError: string | null;
  tamperBusy: boolean;
  onTamper: (id: string) => void;
}

export function ClaimDetail({ claim, tamperAvailable, tamperError, tamperBusy, onTamper }: ClaimDetailProps) {
  const [failedImage, setFailedImage] = useState<string | null>(null);
  const copy = verdictCopy(claim.verdict);
  const checks = verification(claim);
  const failure = reasonText(claim.reason);
  const { signals, device } = claim;
  const diagnostics = claim.verified ? signals.captureDiagnostics : undefined;
  const decidingCheck = diagnostics?.decidingCheck;
  const hasSignals = claim.verdict !== "ACCESSIBLE_FALLBACK";

  return (
    <article aria-labelledby="detail-title" className="detail">
      <header>
        <h2 id="detail-title">{claim.claimId}</h2>
        {claim.captureLabel && <Chip tone="neutral">Dev label: {claim.captureLabel}</Chip>}
        <p className="muted">
          {device.model ?? "Unknown device"}{device.osVersion && ` · Android ${device.osVersion}`} · {new Date(claim.receivedAt).toLocaleString()}
        </p>
      </header>

      <div aria-live="polite" className="status-block">
        <p className="verdict">
          <Chip tone={copy.tone}>{copy.label}</Chip>
          <span>{copy.guidance}</span>
        </p>
        <h3 className="sr-only">Cryptographic verification</h3>
        <ul className="badges">
          {checks.map((check) => (
            <li key={check.label}><Chip tone={check.tone}>{check.label}</Chip></li>
          ))}
        </ul>
        {failure && <p className="error-text">{failure}</p>}
        <p className="muted hash">
          Payload SHA-256 <code title={claim.payloadSha256}>{claim.payloadSha256.slice(0, 12)}…</code>
        </p>
      </div>

      <div className="evidence">
        <figure className="keyframe">
          {failedImage === claim.id ? (
            <p className="placeholder">Keyframe unavailable</p>
          ) : (
            // Served by the verifier on another origin; next/image optimisation does not apply.
            // eslint-disable-next-line @next/next/no-img-element
            <img
              src={claimImageUrl(claim.id)}
              alt={`Keyframe captured for claim ${claim.claimId}`}
              onError={() => setFailedImage(claim.id)}
            />
          )}
          <figcaption className="muted">Keyframe signed with the capture</figcaption>
        </figure>

        <section aria-labelledby="signals-title">
          <h3 id="signals-title">Signal breakdown</h3>
          {hasSignals ? (
            <>
              {signals.spearmanRho !== undefined && (
                <Gauge
                  label="Depth rank correlation (ρs)"
                  hint="higher = more 3D-consistent"
                  value={signals.spearmanRho}
                  min={-1}
                  max={1}
                />
              )}
              {signals.roiHomographyResidual !== undefined && (
                <Gauge
                  label="ROI homography residual"
                  hint="Plane-fit error"
                  value={signals.roiHomographyResidual}
                  min={0}
                  max={10}
                  unit=" px"
                />
              )}
              <dl className="facts">
                <dt>ROI keypoints</dt><dd>{signals.roiKeypoints ?? "—"}</dd>
                <dt>Depth variance</dt><dd>{signals.depthVariance?.toFixed(2) ?? "—"}</dd>
                <dt>Inference backend</dt><dd>{signals.inferenceBackend ?? "—"}</dd>
                <dt>On-device latency</dt><dd>{signals.latencyMs === undefined ? "—" : `${signals.latencyMs} ms`}</dd>
              </dl>
            </>
          ) : (
            <p className="muted">No capture signals: the customer used the accessible standard-review path.</p>
          )}
        </section>
      </div>

      {diagnostics && (
        <section aria-labelledby="capture-diagnostics-title">
          <h3 id="capture-diagnostics-title">Signed capture diagnostics</h3>
          <dl className="facts">
            {decidingCheck && (
              <>
                <dt>Deciding check</dt><dd>{decidingCheck.id.replaceAll("_", " ").toLowerCase()}</dd>
                <dt>Measured</dt><dd>{decidingCheck.measured}</dd>
                <dt>Required</dt><dd>{decidingCheck.required}</dd>
              </>
            )}
            {diagnostics.slideMs !== undefined && <><dt>Slide duration</dt><dd>{(diagnostics.slideMs / 1000).toFixed(1)} s</dd></>}
            {diagnostics.observedHorizontalPx !== undefined && <><dt>Horizontal image movement</dt><dd>{diagnostics.observedHorizontalPx.toFixed(1)} px</dd></>}
            {diagnostics.translationPx !== undefined && <><dt>Rotation-compensated movement</dt><dd>{diagnostics.translationPx.toFixed(1)} px</dd></>}
            {diagnostics.gyroRotationDeg !== undefined && <><dt>Gyro rotation</dt><dd>{diagnostics.gyroRotationDeg.toFixed(1)}°</dd></>}
            {diagnostics.roiFitMethod && <><dt>Fit method</dt><dd>{diagnostics.roiFitMethod.replaceAll("_", " ")}</dd></>}
            {diagnostics.roiInliers !== undefined && <><dt>ROI inliers</dt><dd>{diagnostics.roiInliers} / {signals.roiKeypoints ?? "—"}</dd></>}
          </dl>
        </section>
      )}

      {tamperAvailable && (
        <section className="demo" aria-labelledby="demo-title">
          <h3 id="demo-title">Demo only</h3>
          <p className="muted">Flips one byte of this claim&apos;s stored telemetry, then re-verifies the signature.</p>
          <button type="button" className="danger" disabled={tamperBusy} onClick={() => onTamper(claim.id)}>
            {tamperBusy ? "Tampering…" : "Tamper 1 byte and re-verify"}
          </button>
          {tamperError && <p role="alert" className="error-text">{tamperError}</p>}
        </section>
      )}
    </article>
  );
}
