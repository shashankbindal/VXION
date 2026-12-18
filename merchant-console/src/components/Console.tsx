"use client";

import { useState } from "react";
import { useClaims } from "@/hooks/useClaims";
import { tamperClaim } from "@/lib/api";
import { countByVerdict, type SortOrder, type VerdictFilter, visibleClaims } from "@/lib/claims";
import { ClaimDetail } from "./ClaimDetail";
import { ClaimFilters } from "./ClaimFilters";
import { ClaimList } from "./ClaimList";

export function Console() {
  const { claims, loading, error, refresh } = useClaims();
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [tamperAvailable, setTamperAvailable] = useState(true);
  const [tamperError, setTamperError] = useState<string | null>(null);
  const [tamperBusy, setTamperBusy] = useState(false);

  const [filter, setFilter] = useState<VerdictFilter>("ALL");
  const [order, setOrder] = useState<SortOrder>("newest");

  const visible = visibleClaims(claims, filter, order);
  const selected = visible.find((claim) => claim.id === selectedId) ?? visible[0] ?? null;

  async function handleTamper(id: string) {
    setTamperBusy(true);
    setTamperError(null);
    try {
      if ((await tamperClaim(id)) === "unavailable") setTamperAvailable(false);
      else await refresh();
    } catch (cause) {
      setTamperError(cause instanceof Error ? cause.message : "Tamper request failed");
    } finally {
      setTamperBusy(false);
    }
  }

  return (
    <>
      <header className="app-header">
        <div className="brand">
          <span className="brand-mark">
            <svg width="22" height="22" viewBox="0 0 22 22" aria-hidden="true" focusable="false">
              <rect x="1" y="1" width="20" height="20" rx="5" fill="#233342" />
              <path d="M5.5 6.5 11 16l5.5-9.5" fill="none" stroke="#D8754D" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" />
            </svg>
            <span className="wordmark">VIXION</span>
          </span>
          <h1>Merchant Review Console</h1>
        </div>
        <p className="muted" aria-live="polite">
          {loading ? "Loading claims…" : `${claims.length} ${claims.length === 1 ? "claim" : "claims"}`}
        </p>
      </header>

      {error && (
        <div role="alert" className="banner">
          <span>{error}.{claims.length > 0 && " Showing last known data."}</span>
          <button type="button" onClick={refresh}>Retry</button>
        </div>
      )}

      <main className="layout">
        {loading && <p className="state">Loading claims…</p>}
        {!loading && claims.length === 0 && !error && (
          <p className="state">No claims yet. When a customer submits a capture, it will appear here with its evidence timeline.</p>
        )}
        {!loading && claims.length === 0 && error && <p className="state">Claims could not be loaded.</p>}
        {claims.length > 0 && (
          <>
            <section aria-labelledby="claims-title" className="list-pane">
              <h2 id="claims-title">Claims</h2>
              <ClaimFilters
                counts={countByVerdict(claims)}
                total={claims.length}
                filter={filter}
                order={order}
                onFilter={setFilter}
                onOrder={setOrder}
              />
              {selected ? (
                <ClaimList claims={visible} selectedId={selected.id} onSelect={setSelectedId} />
              ) : (
                <p className="muted" role="status">
                  No claims have this verdict. <button type="button" className="link" onClick={() => setFilter("ALL")}>Show all claims</button>
                </p>
              )}
            </section>
            {selected && (
              <ClaimDetail
                key={selected.id}
                claim={selected}
                tamperAvailable={tamperAvailable}
                tamperError={tamperError}
                tamperBusy={tamperBusy}
                onTamper={handleTamper}
              />
            )}
          </>
        )}
      </main>
      <footer className="app-footer">The reviewer decides.</footer>
    </>
  );
}
