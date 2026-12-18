"use client";

import { useCallback, useEffect, useId, useRef, useState } from "react";
import type { Claim } from "@/lib/api";
import { claimFrames } from "@/lib/frames";
import { MAX_REFERENCE_BYTES, REFERENCE_TYPES, referenceProblem } from "@/lib/reference";

/**
 * Reviewer aid: shows a photo from the reviewer's own computer next to a claim frame. The photo stays in this tab (an
 * object URL, revoked when replaced, removed or unmounted); nothing is uploaded, stored or scored.
 */
export function ReferenceCompare({ claim }: { claim: Claim }) {
  const frames = claimFrames(claim);
  const [reference, setReference] = useState<{ url: string; name: string } | null>(null);
  const [problem, setProblem] = useState<string | null>(null);
  const [frameKey, setFrameKey] = useState(frames[0].key);
  const input = useRef<HTMLInputElement>(null);
  const urlRef = useRef<string | null>(null);
  const hintId = useId();

  const revoke = useCallback(() => {
    if (urlRef.current) URL.revokeObjectURL(urlRef.current);
    urlRef.current = null;
  }, []);
  useEffect(() => revoke, [revoke]);

  const choose = (file: File | undefined) => {
    if (!file) return;
    const found = referenceProblem(file);
    setProblem(found);
    if (found) return;
    revoke();
    urlRef.current = URL.createObjectURL(file);
    setReference({ url: urlRef.current, name: file.name });
  };
  const remove = () => {
    revoke();
    setReference(null);
    setProblem(null);
    if (input.current) input.current.value = "";
  };

  const frame = frames.find((f) => f.key === frameKey) ?? frames[0];

  return (
    <section aria-labelledby="compare-title" className="compare">
      <h3 id="compare-title">Compare with order or catalogue photo</h3>
      <p className="muted" id={hintId}>
        Reviewer aid. VIXION does not compare these photos; you decide. The photo stays on this computer and is never uploaded or stored.
      </p>
      <input
        ref={input}
        type="file"
        className="sr-only"
        tabIndex={-1}
        accept={REFERENCE_TYPES.join(",")}
        aria-label="Reference photo file"
        onChange={(event) => choose(event.target.files?.[0])}
      />
      <div className="compare-actions">
        <button type="button" className="secondary" aria-describedby={hintId} onClick={() => input.current?.click()}>
          {reference ? "Choose a different photo" : "Compare with order or catalogue photo"}
        </button>
        {reference && <button type="button" className="secondary" onClick={remove}>Remove photo</button>}
      </div>
      <p className="muted">JPEG, PNG or WebP, up to {MAX_REFERENCE_BYTES / (1024 * 1024)} MB.</p>
      {problem && <p role="alert" className="error-text">{problem}</p>}

      {reference && (
        <>
          <div className="compare-pick" role="group" aria-label="Claim frame to compare">
            {frames.map((f) => (
              <button key={f.key} type="button" className="secondary" aria-pressed={f.key === frame.key} onClick={() => setFrameKey(f.key)}>
                {f.label}
              </button>
            ))}
          </div>
          <div className="compare-grid">
            <figure>
              {/* A local blob: URL, so next/image does not apply. */}
              {/* eslint-disable-next-line @next/next/no-img-element */}
              <img src={reference.url} alt={`Reference photo ${reference.name}, from your computer`} />
              <figcaption className="muted">Reference photo: {reference.name}</figcaption>
            </figure>
            <figure>
              {/* eslint-disable-next-line @next/next/no-img-element */}
              <img src={frame.src} alt={frame.alt} />
              <figcaption className="muted">Claim {frame.label}</figcaption>
            </figure>
          </div>
        </>
      )}
    </section>
  );
}
