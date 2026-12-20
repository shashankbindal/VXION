"use client";

import { useCallback, useEffect, useId, useRef, useState } from "react";
import { addReview, type Claim, MAX_NOTE_LENGTH, type Review, type ReviewDecision, fetchReviews } from "@/lib/api";
import { decisionLabel, decisions, formatTime } from "@/lib/review";

interface ReviewPanelProps {
  claim: Claim;
  /** Called after a decision was saved, so the claim list can pick up the new review status. */
  onSaved: () => void;
}

/** Record the human decision (choose, optionally add a note, confirm) and read the audit trail. VIXION never decides. */
export function ReviewPanel({ claim, onSaved }: ReviewPanelProps) {
  const [trail, setTrail] = useState<Review[] | null>(null);
  const [trailError, setTrailError] = useState<string | null>(null);
  const [decision, setDecision] = useState<ReviewDecision | null>(null);
  const [note, setNote] = useState("");
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [saved, setSaved] = useState<string | null>(null);
  const confirmRef = useRef<HTMLDivElement>(null);
  const noteId = useId();

  const loadTrail = useCallback(
    async (signal?: AbortSignal) => {
      try {
        setTrail(await fetchReviews(claim.id, signal));
        setTrailError(null);
      } catch (cause) {
        if (signal?.aborted) return;
        setTrailError(cause instanceof Error ? cause.message : "The audit trail could not be loaded");
      }
    },
    [claim.id],
  );

  // Reload when someone else records a decision while this claim is open (the claim list polls and brings the new latest review).
  useEffect(() => {
    const controller = new AbortController();
    const first = setTimeout(() => loadTrail(controller.signal), 0);
    return () => {
      clearTimeout(first);
      controller.abort();
    };
  }, [loadTrail, claim.latestReview?.id]);

  useEffect(() => {
    if (confirming) confirmRef.current?.focus();
  }, [confirming]);

  async function confirm() {
    if (!decision || busy) return;
    setBusy(true);
    setError(null);
    try {
      await addReview(claim.id, decision, note.trim());
      setSaved(decisionLabel(decision));
      setDecision(null);
      setNote("");
      setConfirming(false);
      await loadTrail();
      onSaved();
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "The decision could not be saved");
    } finally {
      setBusy(false);
    }
  }

  return (
    <section aria-labelledby="review-title" className="review">
      <h3 id="review-title">Your review</h3>
      <p className="muted">
        VIXION checks the capture; you decide what happens next. Recording a step does not approve the claim or change the verdict.
      </p>

      {saved && (
        <p role="status" className="notice">
          Recorded: {saved}. It is now in the audit trail below.
        </p>
      )}

      {!confirming ? (
        <form
          onSubmit={(event) => {
            event.preventDefault();
            setSaved(null);
            setConfirming(true);
          }}
        >
          <fieldset className="decisions">
            <legend>Choose the next step</legend>
            {decisions().map((option) => (
              <label key={option.value} className="decision">
                <input
                  type="radio"
                  name={`decision-${claim.id}`}
                  value={option.value}
                  checked={decision === option.value}
                  onChange={() => setDecision(option.value)}
                />
                <span>
                  <strong>{option.label}</strong>
                  <span className="help">{option.description}</span>
                </span>
              </label>
            ))}
          </fieldset>
          <label className="field" htmlFor={noteId}>
            Note (optional)
          </label>
          <textarea
            id={noteId}
            value={note}
            maxLength={MAX_NOTE_LENGTH}
            rows={3}
            onChange={(event) => setNote(event.target.value)}
            aria-describedby={`${noteId}-count`}
          />
          <p id={`${noteId}-count`} className="muted">{note.length} / {MAX_NOTE_LENGTH} characters</p>
          <button type="submit" className="primary" disabled={!decision}>Review before saving</button>
        </form>
      ) : (
        <div ref={confirmRef} tabIndex={-1} className="confirm" role="group" aria-labelledby="confirm-title">
          <h4 id="confirm-title">Record “{decision && decisionLabel(decision)}” for {claim.claimId}?</h4>
          <p className="muted">It is added to the audit trail with your name and the time. Entries cannot be edited or removed; a later decision replaces it as the current step.</p>
          {note.trim() && <p className="note">“{note.trim()}”</p>}
          <div className="actions">
            <button type="button" className="primary" disabled={busy} onClick={confirm}>{busy ? "Saving…" : "Confirm and record"}</button>
            <button type="button" className="secondary" disabled={busy} onClick={() => setConfirming(false)}>Go back</button>
          </div>
          {error && <p role="alert" className="error-text">{error}</p>}
        </div>
      )}

      <h4>Audit trail</h4>
      {trailError && <p role="alert" className="error-text">{trailError}</p>}
      {trail?.length === 0 && <p className="muted">No decisions recorded yet.</p>}
      {trail && trail.length > 0 && (
        <ol className="trail">
          {trail.map((entry) => (
            <li key={entry.id}>
              <strong>{decisionLabel(entry.decision)}</strong>
              <span className="muted">{entry.reviewerName} · <time dateTime={entry.createdAt}>{formatTime(entry.createdAt)}</time></span>
              {entry.note && <span className="note">{entry.note}</span>}
            </li>
          ))}
        </ol>
      )}
    </section>
  );
}
