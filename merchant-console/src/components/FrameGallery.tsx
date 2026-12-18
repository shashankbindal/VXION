"use client";

import { useEffect, useRef, useState } from "react";
import type { Claim } from "@/lib/api";
import { claimFrames } from "@/lib/frames";

/** Thumbnails of the keyframe and the extra sweep frames; a click opens one large in a keyboard-friendly viewer. */
export function FrameGallery({ claim }: { claim: Claim }) {
  const frames = claimFrames(claim);
  const [open, setOpen] = useState<number | null>(null);
  const opener = useRef<HTMLButtonElement | null>(null);
  const closeButton = useRef<HTMLButtonElement | null>(null);

  useEffect(() => {
    if (open !== null) closeButton.current?.focus();
  }, [open]);

  if (frames.length < 2) return null;

  const close = () => {
    setOpen(null);
    opener.current?.focus();
  };
  const step = (by: number) => setOpen((i) => (i === null ? i : (i + by + frames.length) % frames.length));
  const current = open === null ? null : frames[open];

  return (
    <section aria-labelledby="frames-title" className="frames">
      <h3 id="frames-title">Frames from the sweep</h3>
      <p className="muted">
        The same sweep seen from different positions, so you can look at the item from more than one side. These are the
        phone&apos;s 480 × 640 analysis frames, so fine print and small marks may be hard to see.{" "}
        {claim.verified
          ? "Each extra frame's fingerprint is covered by the capture signature."
          : "This claim did not fully verify, so treat these frames as unconfirmed."}
      </p>
      <ul className="thumbs">
        {frames.map((frame, i) => (
          <li key={frame.key}>
            <button
              type="button"
              className="thumb"
              aria-haspopup="dialog"
              onClick={(event) => {
                opener.current = event.currentTarget;
                setOpen(i);
              }}
            >
              {/* Served by the verifier on another origin; next/image optimisation does not apply. */}
              {/* eslint-disable-next-line @next/next/no-img-element */}
              <img src={frame.src} alt={frame.alt} loading="lazy" />
              <span>{frame.label}</span>
            </button>
          </li>
        ))}
      </ul>

      {current && (
        <div
          className="lightbox"
          role="dialog"
          aria-modal="true"
          aria-label={`Enlarged ${current.label}`}
          onKeyDown={(event) => {
            if (event.key === "Escape") close();
            else if (event.key === "ArrowRight") step(1);
            else if (event.key === "ArrowLeft") step(-1);
            else if (event.key === "Tab") {
              // Keep focus inside the dialog while it is open.
              const controls = Array.from(event.currentTarget.querySelectorAll<HTMLElement>("button"));
              const first = controls[0];
              const last = controls[controls.length - 1];
              if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last?.focus(); }
              else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first?.focus(); }
            }
          }}
        >
          <figure>
            {/* eslint-disable-next-line @next/next/no-img-element */}
            <img src={current.src} alt={current.alt} />
            <figcaption>{current.label}</figcaption>
          </figure>
          <div className="lightbox-controls">
            <button type="button" className="secondary" onClick={() => step(-1)}>Previous frame</button>
            <button type="button" className="secondary" onClick={() => step(1)}>Next frame</button>
            <button type="button" className="secondary" ref={closeButton} onClick={close}>Close</button>
          </div>
        </div>
      )}
    </section>
  );
}
