import { readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";
import { contrast } from "./contrast";

const css = readFileSync(join(process.cwd(), "src", "app", "globals.css"), "utf8");
const token = (name: string) => {
  const match = new RegExp(`--${name}:\\s*(#[0-9a-f]{6})`, "i").exec(css);
  if (!match?.[1]) throw new Error(`missing token --${name}`);
  return match[1];
};

// [text token, background token, minimum ratio]
const TEXT_PAIRS: [string, string, number][] = [
  ["ink", "ivory", 4.5], ["ink", "paper", 4.5], ["muted", "paper", 4.5], ["muted", "ivory", 4.5],
  ["pass-fg", "pass-bg", 4.5], ["warn-fg", "warn-bg", 4.5], ["fail-fg", "fail-bg", 4.5], ["neutral-fg", "neutral-bg", 4.5],
  ["terra-ink", "paper", 4.5], ["terra-ink", "ivory", 4.5], ["navy", "paper", 4.5], ["navy", "ivory", 4.5],
  ["paper", "navy", 4.5], ["fail-fg", "warn-bg", 4.5],
  ["teal-ink", "paper", 4.5], ["teal-ink", "ivory", 4.5],
];
// Non-text graphics (gauge fill over track) need 3:1.
const GRAPHIC_PAIRS: [string, string, number][] = [["navy", "line", 3]];

describe("theme contrast (WCAG AA)", () => {
  it.each([...TEXT_PAIRS, ...GRAPHIC_PAIRS])("%s on %s >= %f", (fg, bg, min) => {
    expect(contrast(token(fg), token(bg))).toBeGreaterThanOrEqual(min);
  });
});
