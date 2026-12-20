"use client";

import { useState } from "react";
import { type Claim, claimImageUrl } from "@/lib/api";
import { downloadEvidence } from "@/lib/evidence";
import { statusCopy } from "@/lib/review";
import { attestationTrustCopy, checkLabel, reasonText, verdictCopy, verification } from "@/lib/verdict";
import { Chip } from "./Chip";
import { FrameGallery } from "./FrameGallery";
import { Gauge } from "./Gauge";
import { ReferenceCompare } from "./ReferenceCompare";
import { ReviewPanel } from "./ReviewPanel";
import { Timeline } from "./Timeline";

/** The movement numbers a reviewer compares; each has a one-line meaning because the raw field names are not self-explanatory. */
const MOVEMENT_FACTS = [
  {
    key: "observedHorizontalPx",
    label: "Raw image movement",
    help: "Sideways shift of the item in the image, not corrected for the phone turning. Swinging the phone around the item can cancel it out.",
    unit: " px",
  },
  {
    key: "compensatedHorizontalPx",
    label: "Sideways movement, rotation removed",
    help: "Sideways shift left after subtracting the phone's turning. The app's progress ring and slide target follow this number.",
    unit: " px",
  },
  {
    key: "translationPx",
    label: "Leftover movement after rotation removed",
    help: "Typical size of the item's motion in the image after the phone's turning is subtracted. The low-movement and low-relief checks use it.",
    unit: " px",
  },
  {
    key: "gyroRotationDeg",
    label: "Total phone rotation",
    help: "How far the gyroscope says the phone turned during the sweep. Context for the numbers above, not a verdict on its own.",
    unit: "°",
  },
] as const;

function Fact({ label, help, children }: { label: string; help: string; children: React.ReactNode }) {
  return (
    <>
      <dt>{label}<span className="help">{help}</span></dt>
      <dd>{children}</dd>
    </>
  );
}

interface ClaimDetailProps {
  claim: Claim;
  tamperAvailable: boolean;
  tamperError: string | null;
  tamperBusy: boolean;
  onTamper: (id: string) => void;
  onReviewed: () => void;
}

export function ClaimDetail({ claim, tamperAvailable, tamperError, tamperBusy, onTamper, onReviewed }: ClaimDetailProps) {
  const [failedImage, setFailedImage] = useState<string | null>(null);
  const copy = verdictCopy(claim.verdict);
  const checks = verification(claim);
  const failure = reasonText(claim.reason);
  const { signals, device } = claim;
  const diagnostics = claim.verified ? signals.captureDiagnostics : undefined;
  const decidingCheck = diagnostics?.decidingCheck;
  const trust = attestationTrustCopy(claim);
  const review = statusCopy(claim.reviewStatus);
  const hasSignals = claim.verdict !== "ACCESSIBLE_FALLBACK";

  return (
    <article aria-labelledby="detail-title" className="detail">
      <header>
        <h2 id="detail-title">{claim.claimId}</h2>
        <Chip tone={review.tone}>Review: {review.label}</Chip>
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
        <p className="explanation">{copy.explanation}</p>
        {trust && (
          <p className="trust">
            <Chip tone={trust.tone}>Attestation: {trust.label}</Chip>
            <span>{trust.text}</span>
          </p>
        )}
        <p className="muted hash">
          Payload SHA-256 <code className="hash-value" title="Full digest; select to copy">{claim.payloadSha256}</code>
        </p>
      </div>

      <ReviewPanel key={`review-${claim.id}`} claim={claim} onSaved={onReviewed} />

      <Timeline claim={claim} />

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
                  hint="Plane-fit error, lower looks flatter"
                  value={signals.roiHomographyResidual}
                  min={0}
                  max={diagnostics?.residualLimitPx ?? 10}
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

      <FrameGallery key={`frames-${claim.id}`} claim={claim} />
      <ReferenceCompare key={`compare-${claim.id}`} claim={claim} />

      {diagnostics && (
        <section aria-labelledby="capture-diagnostics-title">
          <h3 id="capture-diagnostics-title">Signed capture diagnostics</h3>
          <dl className="facts">
            {diagnostics.assessmentReason && <><dt>Assessment reason</dt><dd>{checkLabel(diagnostics.assessmentReason)}</dd></>}
            {decidingCheck && (
              <>
                <dt>Deciding check</dt><dd>{checkLabel(decidingCheck.id)}</dd>
                <dt>Measured</dt><dd>{decidingCheck.measured}</dd>
                <dt>Required</dt><dd>{decidingCheck.required}</dd>
              </>
            )}
            {diagnostics.slideMs !== undefined && <><dt>Slide duration</dt><dd>{(diagnostics.slideMs / 1000).toFixed(1)} s</dd></>}
            {MOVEMENT_FACTS.map(({ key, label, help, unit }) => {
              const value = diagnostics[key];
              return value === undefined ? null : (
                <Fact key={key} label={label} help={help}>{value.toFixed(1)}{unit}</Fact>
              );
            })}
            {diagnostics.roiFitMethod && <><dt>Fit method</dt><dd>{diagnostics.roiFitMethod.replaceAll("_", " ")}</dd></>}
            {diagnostics.residualLimitPx !== undefined && <><dt>Residual limit</dt><dd>{diagnostics.residualLimitPx.toFixed(0)} px</dd></>}
            {diagnostics.roiInliers !== undefined && <><dt>ROI inliers</dt><dd>{diagnostics.roiInliers} / {signals.roiKeypoints ?? "—"}</dd></>}
          </dl>
        </section>
      )}

      <section className="export" aria-labelledby="export-title">
        <h3 id="export-title">Keep a record</h3>
        <p className="muted">Saves this claim&apos;s evidence, timeline and verdict explanation as a JSON file. The keyframe image is not included.</p>
        <button type="button" className="secondary" onClick={() => downloadEvidence(claim)}>Export evidence (JSON)</button>
      </section>

      {tamperAvailable && (
        <section className="demo" aria-labelledby="demo-title">
          <h3 id="demo-title">Demo only (admin)</h3>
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
