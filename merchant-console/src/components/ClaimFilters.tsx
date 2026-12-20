import { REVIEW_STATUSES, VERDICTS, type ReviewStatus, type Verdict } from "@/lib/api";
import { type ClaimQuery, DEFAULT_QUERY, type RangeFilter, type SortOrder, type StatusFilter, type VerdictFilter } from "@/lib/claims";
import { statusCopy } from "@/lib/review";
import { verdictCopy } from "@/lib/verdict";

interface ClaimFiltersProps {
  query: ClaimQuery;
  /** What the search box shows; kept apart from `query` so typing stays instant while the address bar catches up. */
  searchText: string;
  counts: Record<Verdict, number>;
  statusCounts: Record<ReviewStatus, number>;
  total: number;
  onSearchText: (text: string) => void;
  onChange: (patch: Partial<ClaimQuery>) => void;
}

const RANGE_LABELS: Record<RangeFilter, string> = { ALL: "Any time", TODAY: "Today", "7D": "Last 7 days", "30D": "Last 30 days" };

/** Search, verdict strip (with counts), review status, date and sort. Every control is a real label + control pair. */
export function ClaimFilters({ query, searchText, counts, statusCounts, total, onSearchText, onChange }: ClaimFiltersProps) {
  const verdicts: { value: VerdictFilter; label: string; count: number }[] = [
    { value: "ALL", label: "All", count: total },
    ...VERDICTS.map((verdict) => ({ value: verdict, label: verdictCopy(verdict).label, count: counts[verdict] })),
  ];
  const changed = JSON.stringify({ ...query, page: 1 }) !== JSON.stringify(DEFAULT_QUERY) || searchText !== "";
  return (
    <div className="filters">
      <label className="field">
        Search by claim ID
        <input type="search" value={searchText} placeholder="For example CLM-1042" onChange={(event) => onSearchText(event.target.value)} />
      </label>
      <ul className="summary-strip" aria-label="Filter by capture verdict">
        {verdicts.map((option) => (
          <li key={option.value}>
            <button type="button" aria-pressed={query.verdict === option.value} onClick={() => onChange({ verdict: option.value })}>
              <strong>{option.count}</strong> {option.label}
            </button>
          </li>
        ))}
      </ul>
      <div className="filter-row">
        <label className="field">
          Review status
          <select value={query.status} onChange={(event) => onChange({ status: event.target.value as StatusFilter })}>
            <option value="ALL">Any status ({total})</option>
            {REVIEW_STATUSES.map((status) => (
              <option key={status} value={status}>{statusCopy(status).label} ({statusCounts[status]})</option>
            ))}
          </select>
        </label>
        <label className="field">
          Received
          <select value={query.range} onChange={(event) => onChange({ range: event.target.value as RangeFilter })}>
            {Object.entries(RANGE_LABELS).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
          </select>
        </label>
        <label className="field">
          Sort by time
          <select value={query.order} onChange={(event) => onChange({ order: event.target.value as SortOrder })}>
            <option value="newest">Newest first</option>
            <option value="oldest">Oldest first</option>
          </select>
        </label>
      </div>
      {changed && (
        <button type="button" className="link" onClick={() => { onSearchText(""); onChange({ ...DEFAULT_QUERY }); }}>Clear filters</button>
      )}
    </div>
  );
}
