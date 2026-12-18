import type { Claim } from "@/lib/api";
import { verdictCopy } from "@/lib/verdict";
import { Chip } from "./Chip";

interface ClaimListProps {
  claims: Claim[];
  selectedId: string | null;
  onSelect: (id: string) => void;
}

export function ClaimList({ claims, selectedId, onSelect }: ClaimListProps) {
  return (
    <nav aria-label="Claims">
      <ul className="claim-list">
        {claims.map((claim) => {
          const copy = verdictCopy(claim.verdict);
          return (
            <li key={claim.id}>
              <button
                type="button"
                className="claim-row"
                aria-current={claim.id === selectedId ? "true" : undefined}
                onClick={() => onSelect(claim.id)}
              >
                <span className="claim-id">{claim.claimId}</span>
                <time dateTime={claim.receivedAt}>{new Date(claim.receivedAt).toLocaleString()}</time>
                <span className="claim-chips">
                  <Chip tone={copy.tone}>{copy.label}</Chip>
                  {!claim.signatureValid && <Chip tone="fail">Signature failed</Chip>}
                </span>
              </button>
            </li>
          );
        })}
      </ul>
    </nav>
  );
}
