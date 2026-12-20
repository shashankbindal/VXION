import { type Claim, REVIEW_STATUSES, type ReviewStatus, VERDICTS, type Verdict } from "./api";

export type VerdictFilter = Verdict | "ALL";
export type StatusFilter = ReviewStatus | "ALL";
export type SortOrder = "newest" | "oldest";
export const RANGES = ["ALL", "TODAY", "7D", "30D"] as const;
export type RangeFilter = (typeof RANGES)[number];

export const PAGE_SIZE = 25;
const DAY_MS = 24 * 60 * 60 * 1000;

/** Everything the claims list is filtered, sorted and paged by. It lives in the URL, so a refresh or a shared link keeps the view. */
export interface ClaimQuery {
  search: string;
  verdict: VerdictFilter;
  status: StatusFilter;
  range: RangeFilter;
  order: SortOrder;
  page: number;
}

export const DEFAULT_QUERY: ClaimQuery = { search: "", verdict: "ALL", status: "ALL", range: "ALL", order: "newest", page: 1 };

const known = <T extends string>(values: readonly T[], value: string | null, fallback: T): T =>
  values.includes(value as T) ? (value as T) : fallback;

export function parseQuery(params: URLSearchParams): ClaimQuery {
  const page = Number.parseInt(params.get("page") ?? "", 10);
  return {
    search: (params.get("q") ?? "").slice(0, 100),
    verdict: known(["ALL", ...VERDICTS], params.get("verdict"), "ALL"),
    status: known(["ALL", ...REVIEW_STATUSES], params.get("status"), "ALL"),
    range: known(RANGES, params.get("range"), "ALL"),
    order: known(["newest", "oldest"], params.get("sort"), "newest"),
    page: Number.isInteger(page) && page > 0 ? page : 1,
  };
}

/** Only non-default values are written, so the plain list has a clean URL. */
export function writeQuery(params: URLSearchParams, query: ClaimQuery): void {
  const entries: [string, string, string][] = [
    ["q", query.search, DEFAULT_QUERY.search],
    ["verdict", query.verdict, DEFAULT_QUERY.verdict],
    ["status", query.status, DEFAULT_QUERY.status],
    ["range", query.range, DEFAULT_QUERY.range],
    ["sort", query.order, DEFAULT_QUERY.order],
    ["page", String(query.page), String(DEFAULT_QUERY.page)],
  ];
  for (const [key, value, fallback] of entries) {
    if (value === fallback) params.delete(key);
    else params.set(key, value);
  }
}

export function countByVerdict(claims: readonly Claim[]): Record<Verdict, number> {
  const counts = Object.fromEntries(VERDICTS.map((v) => [v, 0])) as Record<Verdict, number>;
  for (const claim of claims) counts[claim.verdict] += 1;
  return counts;
}

export function countByStatus(claims: readonly Claim[]): Record<ReviewStatus, number> {
  const counts = Object.fromEntries(REVIEW_STATUSES.map((s) => [s, 0])) as Record<ReviewStatus, number>;
  for (const claim of claims) counts[claim.reviewStatus] += 1;
  return counts;
}

const startOfDay = (date: Date) => new Date(date.getFullYear(), date.getMonth(), date.getDate()).getTime();

function earliest(range: RangeFilter, now: Date): number {
  if (range === "TODAY") return startOfDay(now);
  if (range === "7D") return now.getTime() - 7 * DAY_MS;
  if (range === "30D") return now.getTime() - 30 * DAY_MS;
  return Number.NEGATIVE_INFINITY;
}

/** Applies search, filters and sort; never mutates the input. Search matches the claim reference, case-insensitively. */
export function filterClaims(claims: readonly Claim[], query: ClaimQuery, now: Date): Claim[] {
  const needle = query.search.trim().toLowerCase();
  const since = earliest(query.range, now);
  const kept = claims.filter(
    (claim) =>
      (query.verdict === "ALL" || claim.verdict === query.verdict) &&
      (query.status === "ALL" || claim.reviewStatus === query.status) &&
      (needle === "" || claim.claimId.toLowerCase().includes(needle)) &&
      Date.parse(claim.receivedAt) >= since,
  );
  const direction = query.order === "newest" ? -1 : 1;
  // received_at_utc is ISO-8601 UTC, so comparing the Date value is correct and tolerant of format differences.
  return kept.sort((a, b) => direction * (Date.parse(a.receivedAt) - Date.parse(b.receivedAt) || 0));
}

export interface Page<T> {
  items: T[];
  /** The requested page, clamped to the last one that exists. */
  page: number;
  pageCount: number;
  /** 1-based positions of the first and last item shown; 0 when empty. */
  from: number;
  to: number;
  total: number;
}

export function paginate<T>(items: readonly T[], page: number, size = PAGE_SIZE): Page<T> {
  const pageCount = Math.max(1, Math.ceil(items.length / size));
  const current = Math.min(Math.max(1, page), pageCount);
  const start = (current - 1) * size;
  const slice = items.slice(start, start + size);
  return { items: slice, page: current, pageCount, from: slice.length ? start + 1 : 0, to: start + slice.length, total: items.length };
}

/** A claim waits for a person when VIXION did not pass it cleanly (or its checks failed) and nobody has recorded a final decision. */
export function needsReview(claim: Claim): boolean {
  return claim.reviewStatus !== "DECIDED" && (claim.verdict !== "CAPTURE_CHECKS_PASSED" || !claim.verified);
}

/** Longest-waiting first, so nothing sits at the bottom of the list. */
export function reviewQueue(claims: readonly Claim[]): Claim[] {
  return claims.filter(needsReview).sort((a, b) => Date.parse(a.receivedAt) - Date.parse(b.receivedAt));
}

export interface DayCount {
  /** Local calendar day, YYYY-MM-DD. */
  key: string;
  date: Date;
  total: number;
  byVerdict: Record<Verdict, number>;
}

const dayKey = (date: Date) =>
  `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, "0")}-${String(date.getDate()).padStart(2, "0")}`;

/** The last seven local days ending today, oldest first, zeros included. */
export function lastSevenDays(claims: readonly Claim[], now: Date): DayCount[] {
  const days: DayCount[] = [];
  for (let back = 6; back >= 0; back -= 1) {
    const date = new Date(now.getFullYear(), now.getMonth(), now.getDate() - back);
    days.push({ key: dayKey(date), date, total: 0, byVerdict: countByVerdict([]) });
  }
  const byKey = new Map(days.map((day) => [day.key, day]));
  for (const claim of claims) {
    const day = byKey.get(dayKey(new Date(claim.receivedAt)));
    if (day) {
      day.total += 1;
      day.byVerdict[claim.verdict] += 1;
    }
  }
  return days;
}
