"use client";

import { useRouter, useSearchParams } from "next/navigation";
import { useEffect, useId, useRef, useState } from "react";
import { ApiError } from "@/lib/api";
import { safeNext } from "@/lib/session";
import { useAuth } from "./AuthProvider";
import { BrandMark } from "./BrandMark";
import { DemoAccount } from "./DemoAccount";

export function LoginForm() {
  const router = useRouter();
  const params = useSearchParams();
  const { state, signIn, retry } = useAuth();
  const next = safeNext(params.get("next"));
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [showPassword, setShowPassword] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const emailRef = useRef<HTMLInputElement>(null);
  const errorId = useId();

  useEffect(() => {
    if (state.status === "signedIn") router.replace(next);
  }, [state.status, next, router]);

  useEffect(() => emailRef.current?.focus(), []);

  async function signInWith(emailValue: string, passwordValue: string) {
    if (busy) return;
    setBusy(true);
    setError(null);
    try {
      await signIn(emailValue.trim(), passwordValue);
    } catch (cause) {
      setPassword("");
      setError(cause instanceof ApiError ? cause.message : "Sign-in failed. Try again.");
    } finally {
      setBusy(false);
    }
  }

  function submit(event: React.FormEvent) {
    event.preventDefault();
    void signInWith(email, password);
  }

  const expired = params.get("expired") === "1" && !error;

  return (
    <main className="login">
      <form className="login-card" onSubmit={submit} aria-labelledby="login-title" noValidate>
        <BrandMark variant="lockup" />
        <h1 id="login-title">Sign in to the review console</h1>
        {expired && <p role="status" className="notice">Your session ended. Sign in to carry on where you left off.</p>}
        {state.status === "error" && (
          <p role="alert" className="error-text">
            {state.message}. <button type="button" className="link" onClick={retry}>Check again</button>
          </p>
        )}
        <label>
          Email
          <input
            ref={emailRef}
            type="email"
            name="email"
            autoComplete="username"
            required
            value={email}
            aria-describedby={error ? errorId : undefined}
            onChange={(event) => setEmail(event.target.value)}
          />
        </label>
        <label>
          Password
          <span className="password-field">
            <input
              type={showPassword ? "text" : "password"}
              name="password"
              autoComplete="current-password"
              required
              value={password}
              aria-describedby={error ? errorId : undefined}
              onChange={(event) => setPassword(event.target.value)}
            />
            <button type="button" className="secondary" aria-pressed={showPassword} onClick={() => setShowPassword((now) => !now)}>
              {showPassword ? "Hide password" : "Show password"}
            </button>
          </span>
        </label>
        {error && <p id={errorId} role="alert" className="error-text">{error}</p>}
        <button type="submit" className="primary" disabled={busy || !email.trim() || !password}>
          {busy ? "Signing in…" : "Sign in"}
        </button>
        <p className="muted">VIXION supports the reviewer. The reviewer decides.</p>
      </form>
      <DemoAccount
        busy={busy}
        onSignIn={(demoEmail, demoPassword) => void signInWith(demoEmail, demoPassword)}
        onFill={(demoEmail, demoPassword) => {
          setEmail(demoEmail);
          setPassword(demoPassword);
          setError(null);
        }}
      />
    </main>
  );
}
