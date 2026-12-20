"use client";

import { usePathname, useRouter, useSearchParams } from "next/navigation";
import { useEffect, useMemo, useState } from "react";
import { useClaims } from "@/hooks/useClaims";
import { tamperClaim } from "@/lib/api";
import { countByStatus, countByVerdict, type ClaimQuery, filterClaims, paginate, parseQuery, writeQuery } from "@/lib/claims";
import { useUser } from "./AuthProvider";
import { ClaimDetail } from "./ClaimDetail";
import { ClaimFilters } from "./ClaimFilters";
import { ClaimList } from "./ClaimList";

/** The claims list with the open claim beside it. Filters, page and the open claim live in the address, so a refresh or sign-in keeps your place. */
export function ClaimsWorkspace() {
  const user = useUser();
  const { claims, loading, error, refresh } = useClaims();
  const router = useRouter();
  const pathname = usePathname();
  const params = useSearchParams();
  const query = useMemo(() => parseQuery(params), [params]);
  const selectedParam = params.get("claim");

  const [searchText, setSearchText] = useState(query.search);
  const [tamperAvailable, setTamperAvailable] = useState(true);
  const [tamperError, setTamperError] = useState<string | null>(null);
  const [tamperBusy, setTamperBusy] = useState(false);

  function navigate(next: URLSearchParams) {
    const text = next.toString();
    router.replace(text ? `${pathname}?${text}` : pathname, { scroll: false });
  }

  function change(patch: Partial<ClaimQuery>) {
    const next = new URLSearchParams(params);
    writeQuery(next, { ...query, page: 1, ...patch });
    navigate(next);
  }

  // The box updates at once; the address follows after a short pause so each keystroke is not a navigation.
  useEffect(() => {
    if (searchText === query.search) return;
    const timer = setTimeout(() => change({ search: searchText }), 250);
    return () => clearTimeout(timer);
  });

  const matching = useMemo(() => filterClaims(claims, query, new Date()), [claims, query]);
  const page = paginate(matching, query.page);
  const selected = matching.find((claim) => claim.id === selectedParam) ?? page.items[0] ?? null;

  function select(id: string) {
    const next = new URLSearchParams(params);
    next.set("claim", id);
    navigate(next);
  }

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
      <h1 className="sr-only">Claims</h1>
      {error && (
        <div role="alert" className="banner">
          <span>{error}.{claims.length > 0 && " Showing last known data."}</span>
          <button type="button" onClick={refresh}>Retry</button>
        </div>
      )}

      <div className="layout">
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
                query={query}
                searchText={searchText}
                counts={countByVerdict(claims)}
                statusCounts={countByStatus(claims)}
                total={claims.length}
                onSearchText={setSearchText}
                onChange={change}
              />
              {matching.length > 0 ? (
                <ClaimList page={page} selectedId={selected?.id ?? null} onSelect={select} onPage={(next) => change({ page: next })} />
              ) : (
                <p className="muted" role="status">
                  No claims match these filters. <button type="button" className="link" onClick={() => { setSearchText(""); change({ search: "", verdict: "ALL", status: "ALL", range: "ALL" }); }}>Show all claims</button>
                </p>
              )}
            </section>
            {selected && (
              <ClaimDetail
                key={selected.id}
                claim={selected}
                tamperAvailable={tamperAvailable && user.role === "admin"}
                tamperError={tamperError}
                tamperBusy={tamperBusy}
                onTamper={handleTamper}
                onReviewed={refresh}
              />
            )}
          </>
        )}
      </div>
    </>
  );
}
