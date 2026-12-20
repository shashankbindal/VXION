import { describe, expect, it } from "vitest";
import { type Claim, REVIEW_DECISIONS } from "./api";
import { type ClaimQuery, DEFAULT_QUERY, filterClaims, lastSevenDays, needsReview, paginate, parseQuery, reviewQueue, writeQuery } from "./claims";
import { decisionLabel, decisions, statusCopy } from "./review";
import { generatePassword, initials, loginPath, safeNext } from "./session";

const make = (id: string, over: Partial<Claim> = {}): Claim => ({
  id, claimId: `CLM-${id}`, verdict: "CAPTURE_CHECKS_PASSED", signals: {}, device: {},
  receivedAt: "2026-12-19T10:00:00Z", nonceOk: true, signatureValid: true, verified: true, reason: "OK",
  attestation: "present", attestationSecurityLevel: "TRUSTED_ENVIRONMENT", attestationChallengeMatch: true,
  payloadSha256: "ab".repeat(32), tampered: false, reviewStatus: "NEW", ...over,
});

const NOW = new Date(2026, 11, 19, 15, 0, 0); // local time, so day buckets are the same in every time zone
const at = (daysAgo: number, hour = 9) => new Date(2026, 11, 19 - daysAgo, hour, 0, 0).toISOString();

describe("claim query in the address bar", () => {
  it("round-trips and omits defaults", () => {
    const query: ClaimQuery = { search: "CLM-7", verdict: "RECAPTURE_SUSPECTED", status: "IN_REVIEW", range: "7D", order: "oldest", page: 3 };
    const params = new URLSearchParams("claim=abc");
    writeQuery(params, query);
    expect(parseQuery(params)).toEqual(query);
    expect(params.get("claim")).toBe("abc");
    writeQuery(params, DEFAULT_QUERY);
    expect(params.toString()).toBe("claim=abc");
  });

  it("falls back to defaults for unknown or hostile values", () => {
    const query = parseQuery(new URLSearchParams("verdict=APPROVED&status=x&range=forever&sort=random&page=-4&q=" + "x".repeat(300)));
    expect(query).toMatchObject({ verdict: "ALL", status: "ALL", range: "ALL", order: "newest", page: 1 });
    expect(query.search).toHaveLength(100);
    expect(parseQuery(new URLSearchParams("page=abc")).page).toBe(1);
  });
});

describe("filtering claims", () => {
  const claims = [
    make("1", { claimId: "CLM-1042", receivedAt: at(0) }),
    make("2", { claimId: "ORD-77", verdict: "RECAPTURE_SUSPECTED", reviewStatus: "IN_REVIEW", receivedAt: at(3) }),
    make("3", { claimId: "clm-2000", reviewStatus: "DECIDED", receivedAt: at(20) }),
  ];
  const ids = (query: Partial<ClaimQuery>) => filterClaims(claims, { ...DEFAULT_QUERY, ...query }, NOW).map((c) => c.id);

  it("searches the claim reference, ignoring case and whitespace around it", () => {
    expect(ids({ search: " clm" })).toEqual(["1", "3"]);
    expect(ids({ search: "ord-77" })).toEqual(["2"]);
    expect(ids({ search: "nothing" })).toEqual([]);
  });
  it("filters by review status and by date range", () => {
    expect(ids({ status: "IN_REVIEW" })).toEqual(["2"]);
    expect(ids({ range: "TODAY" })).toEqual(["1"]);
    expect(ids({ range: "7D" })).toEqual(["1", "2"]);
    expect(ids({ range: "30D" })).toEqual(["1", "2", "3"]);
  });
  it("combines filters", () => {
    expect(ids({ verdict: "RECAPTURE_SUSPECTED", status: "IN_REVIEW", range: "7D", search: "ord" })).toEqual(["2"]);
    expect(ids({ verdict: "RECAPTURE_SUSPECTED", status: "DECIDED" })).toEqual([]);
  });
});

describe("pagination", () => {
  const items = Array.from({ length: 60 }, (_, i) => i);
  it("slices pages and reports positions", () => {
    expect(paginate(items, 1, 25)).toMatchObject({ page: 1, pageCount: 3, from: 1, to: 25, total: 60 });
    expect(paginate(items, 3, 25)).toMatchObject({ from: 51, to: 60 });
  });
  it("clamps an out-of-range page and handles an empty list", () => {
    expect(paginate(items, 99, 25).page).toBe(3);
    expect(paginate(items, 0, 25).page).toBe(1);
    expect(paginate([], 1)).toMatchObject({ page: 1, pageCount: 1, from: 0, to: 0, total: 0, items: [] });
  });
});

describe("review queue", () => {
  it("holds claims that did not pass cleanly or failed verification, until a next step is recorded", () => {
    expect(needsReview(make("a"))).toBe(false);
    expect(needsReview(make("a", { verdict: "INSUFFICIENT_EVIDENCE" }))).toBe(true);
    expect(needsReview(make("a", { verified: false, reason: "SIGNATURE_INVALID" }))).toBe(true);
    expect(needsReview(make("a", { verdict: "RECAPTURE_SUSPECTED", reviewStatus: "IN_REVIEW" }))).toBe(true);
    expect(needsReview(make("a", { verdict: "RECAPTURE_SUSPECTED", reviewStatus: "DECIDED" }))).toBe(false);
  });
  it("lists the longest-waiting first", () => {
    const queue = reviewQueue([
      make("new", { verdict: "RECAPTURE_SUSPECTED", receivedAt: at(0) }),
      make("old", { verdict: "INSUFFICIENT_EVIDENCE", receivedAt: at(2) }),
      make("fine"),
    ]);
    expect(queue.map((c) => c.id)).toEqual(["old", "new"]);
  });
});

describe("last seven days", () => {
  it("returns seven local days ending today, zeros included, counted by verdict", () => {
    const days = lastSevenDays(
      [make("a", { receivedAt: at(0, 8) }), make("b", { receivedAt: at(0, 14), verdict: "RECAPTURE_SUSPECTED" }), make("c", { receivedAt: at(6) }), make("d", { receivedAt: at(7) })],
      NOW,
    );
    expect(days).toHaveLength(7);
    expect(days.map((d) => d.total)).toEqual([1, 0, 0, 0, 0, 0, 2]);
    expect(days[6]?.byVerdict).toMatchObject({ CAPTURE_CHECKS_PASSED: 1, RECAPTURE_SUSPECTED: 1 });
  });
});

describe("review wording", () => {
  it("offers exactly the four backend decisions, each explained", () => {
    expect(decisions().map((d) => d.value)).toEqual([...REVIEW_DECISIONS]);
    for (const d of decisions()) expect(d.description.length).toBeGreaterThan(30);
  });
  it("never says approved, fraud or genuine", () => {
    const text = decisions().map((d) => `${d.label} ${d.description}`).join(" ") + (["NEW", "IN_REVIEW", "DECIDED"] as const).map((s) => statusCopy(s).label).join(" ");
    expect(text).not.toMatch(/approv(ed|e)\b(?! it)|fraud|genuine|authentic|rejected/i);
    expect(decisionLabel("ESCALATE")).toBe("Escalate to a senior reviewer");
  });
});

describe("session helpers", () => {
  it("only accepts paths inside this console after sign-in", () => {
    expect(safeNext("/claims?claim=abc")).toBe("/claims?claim=abc");
    for (const bad of ["https://evil.example", "//evil.example", "/\\evil", "javascript:alert(1)", "/login", "", null, undefined]) {
      expect(safeNext(bad)).toBe("/");
    }
  });
  it("builds the sign-in address with the place to return to", () => {
    expect(loginPath("/claims?claim=a b")).toBe("/login?next=%2Fclaims%3Fclaim%3Da+b");
    expect(loginPath("/", true)).toBe("/login?expired=1");
    expect(loginPath("/team", true)).toBe("/login?next=%2Fteam&expired=1");
  });
  it("generates unambiguous random temporary passwords", () => {
    const first = generatePassword();
    expect(first).toHaveLength(16);
    expect(first).toMatch(/^[A-HJ-NP-Za-km-z2-9]+$/);
    expect(generatePassword()).not.toBe(first);
    expect(generatePassword(24)).toHaveLength(24);
  });
  it("makes initials", () => {
    expect(initials("Ada Lovelace King")).toBe("AK");
    expect(initials("ada")).toBe("A");
    expect(initials("  ")).toBe("?");
  });
});
