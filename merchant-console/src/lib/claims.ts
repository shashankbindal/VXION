import { type Claim, VERDICTS, type Verdict } from "./api";

export type VerdictFilter = Verdict | "ALL";
export type SortOrder = "newest" | "oldest";

export function countByVerdict(claims: readonly Claim[]): Record<Verdict, number> {
  const counts = Object.fromEntries(VERDICTS.map((v) => [v, 0])) as Record<Verdict, number>;
  for (const claim of claims) counts[claim.verdict] += 1;
  return counts;
}

export function visibleClaims(claims: readonly Claim[], filter: VerdictFilter, order: SortOrder): Claim[] {
  const kept = filter === "ALL" ? [...claims] : claims.filter((claim) => claim.verdict === filter);
  const direction = order === "newest" ? -1 : 1;
  // received_at_utc is ISO-8601 UTC, so comparing the Date value is correct and tolerant of format differences.
  return kept.sort((a, b) => direction * (Date.parse(a.receivedAt) - Date.parse(b.receivedAt) || 0));
}
