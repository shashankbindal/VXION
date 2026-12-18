"use client";

import { useState } from "react";
import { useClaims } from "@/hooks/useClaims";
import { tamperClaim } from "@/lib/api";
import { ClaimDetail } from "./ClaimDetail";
import { ClaimList } from "./ClaimList";

export function Console() {
  const { claims, loading, error, refresh } = useClaims();
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [tamperAvailable, setTamperAvailable] = useState(true);
  const [tamperError, setTamperError] = useState<string | null>(null);
  const [tamperBusy, setTamperBusy] = useState(false);

  const sorted = [...claims].sort((a, b) => b.receivedAt.localeCompare(a.receivedAt));
  const selected = sorted.find((claim) => claim.id === selectedId) ?? sorted[0] ?? null;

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
        <h1>VIXION Merchant Review Console</h1>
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
          <p className="state">No claims yet. Submitted captures will appear here.</p>
        )}
        {!loading && claims.length === 0 && error && <p className="state">Claims could not be loaded.</p>}
        {selected && (
          <>
            <section aria-labelledby="claims-title" className="list-pane">
              <h2 id="claims-title">Claims</h2>
              <ClaimList claims={sorted} selectedId={selected.id} onSelect={setSelectedId} />
            </section>
            <ClaimDetail
              key={selected.id}
              claim={selected}
              tamperAvailable={tamperAvailable}
              tamperError={tamperError}
              tamperBusy={tamperBusy}
              onTamper={handleTamper}
            />
          </>
        )}
      </main>
    </>
  );
}
