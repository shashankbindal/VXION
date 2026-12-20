import { REVIEW_DECISIONS, type ReviewDecision, type ReviewStatus } from "./api";
import type { Tone } from "./verdict";

interface DecisionCopy {
  label: string;
  /** What choosing it means in practice. Always a next step for people, never a ruling on the claim. */
  description: string;
}

/** The reviewer decides. These are next steps, so none of them says a claim is approved, genuine or fraudulent. */
const DECISION_COPY: Record<ReviewDecision, DecisionCopy> = {
  PROCEED_ORDINARY_CHECKS: {
    label: "Continue with ordinary checks",
    description: "Nothing here stops your usual claim process. Carry on as you normally would; this is not an approval.",
  },
  REQUEST_RETRY: {
    label: "Ask the customer to retry",
    description: "Ask the customer to capture the item again, for example with better light or a steadier sweep.",
  },
  STANDARD_REVIEW: {
    label: "Review by hand",
    description: "A person goes through the claim without relying on the capture checks. It stays open until someone records another decision.",
  },
  ESCALATE: {
    label: "Escalate to a senior reviewer",
    description: "Pass the claim to someone with more authority to look at. It stays open until someone records another decision.",
  },
};

export function decisions(): { value: ReviewDecision; label: string; description: string }[] {
  return REVIEW_DECISIONS.map((value) => ({ value, ...DECISION_COPY[value] }));
}

export function decisionLabel(decision: ReviewDecision): string {
  return DECISION_COPY[decision].label;
}

const STATUS_COPY: Record<ReviewStatus, { label: string; tone: Tone }> = {
  NEW: { label: "Not reviewed", tone: "neutral" },
  IN_REVIEW: { label: "In review", tone: "warn" },
  DECIDED: { label: "Next step recorded", tone: "pass" },
};

export function statusCopy(status: ReviewStatus): { label: string; tone: Tone } {
  return STATUS_COPY[status];
}

const TIME = new Intl.DateTimeFormat(undefined, { dateStyle: "medium", timeStyle: "short" });

export function formatTime(iso: string): string {
  const parsed = new Date(iso);
  return Number.isNaN(parsed.getTime()) ? iso : TIME.format(parsed);
}
