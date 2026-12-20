"use client";

import Link from "next/link";
import { useState, useMemo } from "react";
import { useClaims } from "@/hooks/useClaims";
import { REVIEW_STATUSES, VERDICTS } from "@/lib/api";
import { countByStatus, countByVerdict, lastSevenDays, reviewQueue } from "@/lib/claims";
import { formatTime, statusCopy } from "@/lib/review";
import { verdictCopy } from "@/lib/verdict";
import { useUser } from "./AuthProvider";
import { Chip } from "./Chip";

const QUEUE_SHOWN = 8;
const dayLabel = new Intl.DateTimeFormat(undefined, { weekday: "short", day: "numeric", month: "short" });

export function Overview() {
  const [details, setDetails] = useState(false);
  const user = useUser();
  const { claims, loading, error, refresh } = useClaims();
  const queue = useMemo(() => reviewQueue(claims), [claims]);
  const byVerdict = useMemo(() => countByVerdict(claims), [claims]);
  const byStatus = useMemo(() => countByStatus(claims), [claims]);
  // Recomputed with the claims so the week rolls over without a reload.
  const days = useMemo(() => lastSevenDays(claims, new Date()), [claims]);
  const busiest = Math.max(1, ...days.map((day) => day.total));

  const colors = ["#159487", "#e07850", "#efb649", "#7376bf"];
  let end = 0;
  const segments = VERDICTS.map((key, index) => {
    const start = end;
    end += 100 * byVerdict[key] / (claims.length || 1);
    return `${colors[index]} ${start}% ${end}%`;
  });
  const metrics = [
    ["Total claims", claims.length, "/claims", "M4 6h16v15H4z M8 3h8v5H8z M8 12h8 M8 16h5"],
    ["Needs review", queue.length, "#queue-title", "M12 3 2 21h20z M12 10v4 M12 17v.2"],
    ["In review", byStatus.IN_REVIEW, "/claims?status=IN_REVIEW", "M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0 M12 6v6l4 2"],
    ["Decided", byStatus.DECIDED, "/claims?status=DECIDED", "M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0 M7 12l3 3 7-7"],
  ] as const;

  return (
    <div className="overview">
      <div className="dash-head">
        <div><h1>Claims overview</h1><p className="muted">Welcome back, {user.displayName}</p></div>
        <Link href="/claims">Open claims →</Link>
      </div>

      {error && (
        <div role="alert" className="banner">
          <span>{error}.{claims.length > 0 && " Showing last known data."}</span>
          <button type="button" onClick={refresh}>Retry</button>
        </div>
      )}
      {loading && <p className="state" role="status">Loading claims…</p>}

      {!loading && (!error || claims.length > 0) && (
        <>
          <div className="metrics">
            {metrics.map(([label, value, href, path]) => (
              <Link key={label} className="card" href={href}>
                <svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round"><path d={path}/></svg>
                {label}<strong>{value}</strong>
              </Link>
            ))}
          </div>
          <div className="analytics">
            <section className="card" aria-labelledby="week-title">
              <div className="dash-head">
                <div><h2 id="week-title">Claims received</h2>
                  <p className="muted">Last 7 days · {days.reduce((sum, day) => sum + day.total, 0)} total</p>
                </div>
                <button className="secondary" aria-pressed={details} onClick={() => setDetails(!details)}>{details ? "Show chart" : "Show table"}</button>
              </div>
              {!details && <div className="volume">
                {days.map(day => (
                  <div key={day.key} title={dayLabel.format(day.date)}>
                    <strong>{day.total}</strong>
                    <i style={{height: `${day.total / busiest * 74}%`}} />
                    <time dateTime={day.key}>{day.date.toLocaleDateString(undefined, {weekday:"short"})}</time>
                  </div>
                ))}
              </div>}
              <div className={details ? "daily-data" : "sr-only"}>
            <table className="week">
              <caption className="sr-only">Claims received per day over the last seven days, by capture verdict</caption>
              <thead>
                <tr>
                  <th scope="col">Day</th>
                  <th scope="col">Claims</th>
                  {VERDICTS.map((verdict) => <th key={verdict} scope="col">{verdictCopy(verdict).label}</th>)}
                </tr>
              </thead>
              <tbody>
                {days.map((day) => (
                  <tr key={day.key}>
                    <th scope="row">{dayLabel.format(day.date)}</th>
                    <td>
                      {day.total}
                    </td>
                    {VERDICTS.map((verdict) => <td key={verdict}>{day.byVerdict[verdict]}</td>)}
                  </tr>
                ))}
              </tbody>
            </table>
              </div>
            </section>
            <section className="card" aria-labelledby="verdict-title">
              <h2 id="verdict-title">Capture results</h2>
              <div className="result-ring" aria-hidden="true" style={{background: claims.length ? `conic-gradient(${segments.join(",")})` : "var(--neutral-bg)"}}>
                <div><strong>{claims.length}</strong>All claims</div>
              </div>
              <div className="results">
                {VERDICTS.map((key, index) => (
                  <Link key={key} href={`/claims?verdict=${key}`}>
                    <i style={{background: colors[index]}}/>
                    <strong>{byVerdict[key]}</strong> {verdictCopy(key).label}
                  </Link>
                ))}
              </div>
            </section>
          </div>
          <section className="card">
            <h2>Review status</h2>
            <div className="pipeline">
              {REVIEW_STATUSES.map(key => (
                <Link key={key} href={`/claims?status=${key}`}>
                  <strong>{byStatus[key]}</strong> {statusCopy(key).label}
                  <span><i style={{width: `${100 * byStatus[key] / (claims.length || 1)}%`}}/></span>
                </Link>
              ))}
            </div>
          </section>
          <section aria-labelledby="queue-title" className="card">
            <h2 id="queue-title">Needs review <span className="count">{queue.length}</span></h2>
            <p className="muted">Oldest first · Flagged captures and failed verifications awaiting a decision.</p>
            {queue.length === 0 ? (
              <p className="muted">Nothing is waiting for a person right now.</p>
            ) : (
              <ul className="queue">
                {queue.slice(0, QUEUE_SHOWN).map((claim) => {
                  const verdict = verdictCopy(claim.verdict);
                  const status = statusCopy(claim.reviewStatus);
                  return (
                    <li key={claim.id}>
                      <Link href={`/claims?claim=${encodeURIComponent(claim.id)}`}>
                        <span className="claim-id">{claim.claimId}</span>
                        <time dateTime={claim.receivedAt}>{formatTime(claim.receivedAt)}</time>
                        <span className="claim-chips">
                          <Chip tone={verdict.tone}>{verdict.label}</Chip>
                          <Chip tone={status.tone}>{status.label}</Chip>
                          {!claim.verified && <Chip tone="fail">Verification failed</Chip>}
                        </span>
                      </Link>
                    </li>
                  );
                })}
              </ul>
            )}
            {queue.length > QUEUE_SHOWN && (
              <p><Link href="/claims?status=NEW&sort=oldest">Browse new claims</Link></p>
            )}
          </section>

        </>
      )}
    </div>
  );
}
