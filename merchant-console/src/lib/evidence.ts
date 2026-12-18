import type { Claim } from "./api";
import { timeline, verdictCopy } from "./verdict";

/** A self-describing record the merchant can keep. Contains no image data. */
export function buildEvidenceExport(claim: Claim, exportedAt: Date = new Date()) {
  const copy = verdictCopy(claim.verdict);
  return {
    exportedAtUtc: exportedAt.toISOString(),
    notice:
      "Capture evidence for human review. This is not a refund approval and does not confirm fraud. The reviewer makes the decision.",
    claim,
    verdictExplanation: { label: copy.label, guidance: copy.guidance, explanation: copy.explanation },
    timeline: timeline(claim).map(({ title, result, detail }) => ({ step: title, result, detail: detail ?? null })),
  };
}

export function evidenceFilename(claim: Claim): string {
  return `vixion-evidence-${claim.claimId.replace(/[^A-Za-z0-9._-]/g, "_")}-${claim.id.slice(0, 8)}.json`;
}

/** Browser-only: triggers a download of the claim's evidence as JSON. */
export function downloadEvidence(claim: Claim): void {
  const blob = new Blob([JSON.stringify(buildEvidenceExport(claim), null, 2)], { type: "application/json" });
  const url = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.href = url;
  link.download = evidenceFilename(claim);
  link.click();
  URL.revokeObjectURL(url);
}
