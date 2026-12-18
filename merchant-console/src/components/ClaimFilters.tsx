import { VERDICTS, type Verdict } from "@/lib/api";
import type { SortOrder, VerdictFilter } from "@/lib/claims";
import { verdictCopy } from "@/lib/verdict";

interface ClaimFiltersProps {
  counts: Record<Verdict, number>;
  total: number;
  filter: VerdictFilter;
  order: SortOrder;
  onFilter: (filter: VerdictFilter) => void;
  onOrder: (order: SortOrder) => void;
}

/** Summary strip: counts per verdict, doubling as the verdict filter. */
export function ClaimFilters({ counts, total, filter, order, onFilter, onOrder }: ClaimFiltersProps) {
  const options: { value: VerdictFilter; label: string; count: number }[] = [
    { value: "ALL", label: "All", count: total },
    ...VERDICTS.map((verdict) => ({ value: verdict, label: verdictCopy(verdict).label, count: counts[verdict] })),
  ];
  return (
    <div className="filters">
      <ul className="summary-strip" aria-label="Filter by verdict">
        {options.map((option) => (
          <li key={option.value}>
            <button type="button" aria-pressed={filter === option.value} onClick={() => onFilter(option.value)}>
              <strong>{option.count}</strong> {option.label}
            </button>
          </li>
        ))}
      </ul>
      <label className="sort">
        Sort by time
        <select value={order} onChange={(event) => onOrder(event.target.value as SortOrder)}>
          <option value="newest">Newest first</option>
          <option value="oldest">Oldest first</option>
        </select>
      </label>
    </div>
  );
}
