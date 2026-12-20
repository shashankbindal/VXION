"use client";

import Link from "next/link";
import { useMemo } from "react";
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
  const user = useUser();
  const { claims, loading, error, refresh } = useClaims();
  const queue = useMemo(() => reviewQueue(claims), [claims]);
  const byVerdict = useMemo(() => countByVerdict(claims), [claims]);
  const byStatus = useMemo(() => countByStatus(claims), [claims]);
  // Recomputed with the claims so the week rolls over without a reload.
  const days = useMemo(() => lastSevenDays(claims, new Date()), [claims]);
  const busiest = Math.max(1, ...days.map((day) => day.total));

  return (
    <div className="overview">
      <h1>Overview</h1>
      <p className="muted">Hello, {user.displayName}. VIXION checks each capture; you decide what happens next.</p>

      {error && (
        <div role="alert" className="banner">
          <span>{error}.{claims.length > 0 && " Showing last known data."}</span>
          <button type="button" onClick={refresh}>Retry</button>
        </div>
      )}
      {loading && <p className="state" role="status">Loading claims…</p>}

      {!loading && (
        <>
          <section aria-labelledby="queue-title" className="card">
            <h2 id="queue-title">Needs review <span className="count">{queue.length}</span></h2>
            <p className="muted">Claims whose capture checks did not pass cleanly, or whose verification failed, with no next step recorded yet. Longest waiting first.</p>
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
              <p><Link href="/claims?status=NEW&sort=oldest">See all {queue.length} in Claims</Link></p>
            )}
          </section>

          <div className="two-up">
            <section aria-labelledby="verdict-title" className="card">
              <h2 id="verdict-title">By capture verdict</h2>
              <ul className="stat-list">
                {VERDICTS.map((verdict) => (
                  <li key={verdict}>
                    <Link href={`/claims?verdict=${verdict}`}>
                      <strong>{byVerdict[verdict]}</strong> {verdictCopy(verdict).label}
                    </Link>
                  </li>
                ))}
              </ul>
            </section>
            <section aria-labelledby="status-title" className="card">
              <h2 id="status-title">By review status</h2>
              <ul className="stat-list">
                {REVIEW_STATUSES.map((status) => (
                  <li key={status}>
                    <Link href={`/claims?status=${status}`}>
                      <strong>{byStatus[status]}</strong> {statusCopy(status).label}
                    </Link>
                  </li>
                ))}
              </ul>
            </section>
          </div>

          <section aria-labelledby="week-title" className="card">
            <h2 id="week-title">Last 7 days</h2>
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
                      <span className="bar-cell">
                        <span className="bar" aria-hidden="true" style={{ width: `${(day.total / busiest) * 100}%` }} />
                        <strong>{day.total}</strong>
                      </span>
                    </td>
                    {VERDICTS.map((verdict) => <td key={verdict}>{day.byVerdict[verdict]}</td>)}
                  </tr>
                ))}
              </tbody>
            </table>
          </section>
        </>
      )}
    </div>
  );
}
