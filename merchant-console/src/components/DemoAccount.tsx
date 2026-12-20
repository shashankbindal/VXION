"use client";

import { useEffect, useRef, useState } from "react";
import { fetchDemoLogin, type DemoLogin } from "@/lib/api";

type Field = "email" | "password";

/** Shown only when the backend is in demo mode and publishes a demo reviewer; otherwise renders nothing, silently. */
export function DemoAccount({ onFill, onSignIn, busy }: {
  onFill: (email: string, password: string) => void;
  onSignIn: (email: string, password: string) => void;
  busy: boolean;
}) {
  const [demo, setDemo] = useState<DemoLogin | null>(null);
  const [message, setMessage] = useState("");
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);

  useEffect(() => {
    const controller = new AbortController();
    void fetchDemoLogin(controller.signal).then((result) => {
      if (!controller.signal.aborted) setDemo(result);
    });
    return () => {
      controller.abort();
      clearTimeout(timer.current);
    };
  }, []);

  if (!demo) return null;

  function say(text: string) {
    setMessage(text);
    clearTimeout(timer.current);
    timer.current = setTimeout(() => setMessage(""), 4000);
  }

  async function copy(field: Field) {
    if (!demo) return;
    try {
      await navigator.clipboard.writeText(demo[field]);
      say(field === "email" ? "Email copied to the clipboard." : "Password copied to the clipboard.");
    } catch {
      say("Copying is not available here. Select the text and copy it by hand.");
    }
  }

  return (
    <section className="demo-card" aria-labelledby="demo-title">
      <h2 id="demo-title">Demo account</h2>
      <p className="muted">{demo.note}</p>
      <dl>
        <div>
          <dt id="demo-email-label">Demo email</dt>
          <dd>
            <code aria-labelledby="demo-email-label">{demo.email}</code>
            <button type="button" className="secondary" onClick={() => void copy("email")}>Copy email</button>
          </dd>
        </div>
        <div>
          <dt id="demo-password-label">Demo password</dt>
          <dd>
            <code aria-labelledby="demo-password-label">{demo.password}</code>
            <button type="button" className="secondary" onClick={() => void copy("password")}>Copy password</button>
          </dd>
        </div>
      </dl>
      <div className="actions">
        <button type="button" className="primary" disabled={busy} onClick={() => onSignIn(demo.email, demo.password)}>
          {busy ? "Signing in…" : "Sign in with demo account"}
        </button>
        <button type="button" className="secondary" onClick={() => onFill(demo.email, demo.password)}>Fill the form</button>
      </div>
      <p role="status" className="muted">{message}</p>
    </section>
  );
}
