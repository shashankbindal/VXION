import type { Claim } from "@/lib/api";
import type { Page } from "@/lib/claims";
import { formatTime, statusCopy } from "@/lib/review";
import { verdictCopy } from "@/lib/verdict";
import { Chip } from "./Chip";

interface ClaimListProps {
  page: Page<Claim>;
  selectedId: string | null;
  onSelect: (id: string) => void;
  onPage: (page: number) => void;
}

export function ClaimList({ page, selectedId, onSelect, onPage }: ClaimListProps) {
  return (
    <>
      <nav aria-label="Claims">
        <ul className="claim-list">
          {page.items.map((claim) => {
            const copy = verdictCopy(claim.verdict);
            const status = statusCopy(claim.reviewStatus);
            return (
              <li key={claim.id}>
                <button
                  type="button"
                  className="claim-row"
                  aria-current={claim.id === selectedId ? "true" : undefined}
                  onClick={() => onSelect(claim.id)}
                >
                  <span className="claim-id">{claim.claimId}</span>
                  <time dateTime={claim.receivedAt}>{formatTime(claim.receivedAt)}</time>
                  <span className="claim-chips">
                    <Chip tone={copy.tone}>{copy.label}</Chip>
                    <Chip tone={status.tone}>{status.label}</Chip>
                    {!claim.signatureValid && <Chip tone="fail">Signature failed</Chip>}
                  </span>
                </button>
              </li>
            );
          })}
        </ul>
      </nav>
      <nav aria-label="Pages" className="pager">
        <p className="muted" role="status">Showing {page.from}–{page.to} of {page.total}</p>
        {page.pageCount > 1 && (
          <div className="pager-buttons">
            <button type="button" className="secondary" disabled={page.page <= 1} onClick={() => onPage(page.page - 1)}>Previous</button>
            <span className="muted">Page {page.page} of {page.pageCount}</span>
            <button type="button" className="secondary" disabled={page.page >= page.pageCount} onClick={() => onPage(page.page + 1)}>Next</button>
          </div>
        )}
      </nav>
    </>
  );
}
