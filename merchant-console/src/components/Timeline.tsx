import type { Claim } from "@/lib/api";
import { timeline } from "@/lib/verdict";
import { Chip } from "./Chip";

const TONE_WORD = { pass: "Passed", warn: "Needs attention", fail: "Failed", neutral: "Recorded" } as const;

export function Timeline({ claim }: { claim: Claim }) {
  return (
    <section aria-labelledby="timeline-title">
      <h3 id="timeline-title">Evidence timeline</h3>
      <ol className="timeline">
        {timeline(claim).map((step) => (
          <li key={step.id}>
            <span className="timeline-title">{step.title}</span>
            <Chip tone={step.tone}>
              {step.result !== TONE_WORD[step.tone] && <span className="sr-only">{TONE_WORD[step.tone]}: </span>}
              {step.result}
            </Chip>
            {step.detail && <span className="muted">{step.detail}</span>}
          </li>
        ))}
      </ol>
    </section>
  );
}
