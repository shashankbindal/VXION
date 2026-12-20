"use client";

import { useEffect, useId, useRef, useState } from "react";
import { initials } from "@/lib/session";
import { useAuth, useUser } from "./AuthProvider";

export function UserMenu() {
  const user = useUser();
  const { signOut } = useAuth();
  const [open, setOpen] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const root = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const menuId = useId();

  useEffect(() => {
    if (!open) return;
    const away = (event: MouseEvent) => {
      if (!root.current?.contains(event.target as Node)) setOpen(false);
    };
    const escape = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        setOpen(false);
        trigger.current?.focus();
      }
    };
    document.addEventListener("mousedown", away);
    document.addEventListener("keydown", escape);
    return () => {
      document.removeEventListener("mousedown", away);
      document.removeEventListener("keydown", escape);
    };
  }, [open]);

  async function handleSignOut() {
    setError(null);
    if (!(await signOut())) setError("Could not reach the verifier, so you are still signed in. Try again.");
  }

  return (
    <div className="user-menu" ref={root}>
      <button ref={trigger} type="button" className="user-trigger" aria-expanded={open} aria-controls={menuId} onClick={() => setOpen((now) => !now)}>
        <span className="avatar" aria-hidden="true">{initials(user.displayName)}</span>
        <span className="user-name">{user.displayName}</span>
      </button>
      {open && (
        <div id={menuId} className="menu" role="group" aria-label="Account">
          <p><strong>{user.displayName}</strong></p>
          <p className="muted">{user.email}</p>
          <p className="muted">Role: {user.role === "admin" ? "Admin" : "Reviewer"}</p>
          <button type="button" className="secondary" onClick={handleSignOut}>Sign out</button>
          {error && <p role="alert" className="error-text">{error}</p>}
        </div>
      )}
    </div>
  );
}
