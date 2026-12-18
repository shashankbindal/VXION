import type { Tone } from "@/lib/verdict";

/** Status pill; meaning is carried by the text and the glyph, never by colour alone. */
const GLYPH: Record<Tone, string> = { pass: "✓", warn: "!", fail: "✕", neutral: "–" };

export function Chip({ tone, children }: { tone: Tone; children: React.ReactNode }) {
  return (
    <span className={`chip chip-${tone}`}>
      <span aria-hidden="true">{GLYPH[tone]}</span>
      {children}
    </span>
  );
}
