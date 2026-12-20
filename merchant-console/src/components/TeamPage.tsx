"use client";

import { useCallback, useEffect, useState } from "react";
import { createUser, fetchUsers, MIN_PASSWORD_LENGTH, ROLES, type Role, updateUser, type User } from "@/lib/api";
import { formatTime } from "@/lib/review";
import { generatePassword } from "@/lib/session";
import { useUser } from "./AuthProvider";
import { Chip } from "./Chip";

const ROLE_LABEL: Record<Role, string> = { admin: "Admin", reviewer: "Reviewer" };
const ROLE_HELP: Record<Role, string> = {
  admin: "Reviews claims and manages the team.",
  reviewer: "Reviews claims and records next steps.",
};

/** A temporary password the admin must hand over; it is held only in this tab, shown once, and never fetched again. */
interface Handover {
  name: string;
  email: string;
  password: string;
}

export function TeamPage() {
  const me = useUser();
  const [users, setUsers] = useState<User[] | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [handover, setHandover] = useState<Handover | null>(null);
  const [copied, setCopied] = useState(false);

  const load = useCallback(async (signal?: AbortSignal) => {
    try {
      setUsers(await fetchUsers(signal));
      setLoadError(null);
    } catch (cause) {
      if (signal?.aborted) return;
      setLoadError(cause instanceof Error ? cause.message : "The team could not be loaded");
    }
  }, []);

  useEffect(() => {
    if (me.role !== "admin") return;
    const controller = new AbortController();
    const first = setTimeout(() => load(controller.signal), 0);
    return () => {
      clearTimeout(first);
      controller.abort();
    };
  }, [load, me.role]);

  if (me.role !== "admin") {
    return (
      <div className="team">
        <h1>Team</h1>
        <p className="state" role="status">Only admins can manage the team. Ask an admin if you need an account changed.</p>
      </div>
    );
  }

  async function copy(text: string) {
    try {
      await navigator.clipboard.writeText(text);
      setCopied(true);
    } catch {
      setCopied(false); // the password is selectable text, so it can still be copied by hand
    }
  }

  function reveal(next: Handover | null) {
    setCopied(false);
    setHandover(next);
  }

  return (
    <div className="team">
      <h1>Team</h1>
      <p className="muted">People who can sign in to this console. Users cannot change their own password yet, so an admin resets it here.</p>

      {handover && (
        <section role="status" className="card handover" aria-labelledby="handover-title">
          <h2 id="handover-title">Temporary password for {handover.name}</h2>
          <p>
            Give <strong>{handover.email}</strong> this password through a private channel. It is shown only now and cannot be looked up later.
          </p>
          <p><code className="hash-value">{handover.password}</code></p>
          <div className="actions">
            <button type="button" className="secondary" onClick={() => copy(handover.password)}>{copied ? "Copied" : "Copy password"}</button>
            <button type="button" className="primary" onClick={() => reveal(null)}>I have shared it, hide it</button>
          </div>
        </section>
      )}

      <AddUser
        onCreated={(user, password) => {
          reveal({ name: user.displayName, email: user.email, password });
          return load();
        }}
      />

      <section aria-labelledby="members-title" className="card">
        <h2 id="members-title">Members</h2>
        {loadError && <p role="alert" className="error-text">{loadError} <button type="button" className="link" onClick={() => load()}>Retry</button></p>}
        {!users && !loadError && <p className="muted">Loading the team…</p>}
        {users && (
          <table className="members">
            <caption className="sr-only">Users who can sign in</caption>
            <thead>
              <tr><th scope="col">Person</th><th scope="col">Role</th><th scope="col">Status</th><th scope="col">Added</th><th scope="col">Actions</th></tr>
            </thead>
            <tbody>
              {users.map((user) => (
                <MemberRow
                  key={user.id}
                  user={user}
                  isMe={user.id === me.id}
                  onChanged={load}
                  onPassword={(password) => reveal({ name: user.displayName, email: user.email, password })}
                />
              ))}
            </tbody>
          </table>
        )}
      </section>
    </div>
  );
}

function AddUser({ onCreated }: { onCreated: (user: User, password: string) => Promise<void> }) {
  const [email, setEmail] = useState("");
  const [name, setName] = useState("");
  const [role, setRole] = useState<Role>("reviewer");
  const [password, setPassword] = useState(() => generatePassword());
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function submit(event: React.FormEvent) {
    event.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const user = await createUser({ email: email.trim(), displayName: name.trim(), role, password });
      await onCreated(user, password);
      setEmail("");
      setName("");
      setPassword(generatePassword());
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "The user could not be created");
    } finally {
      setBusy(false);
    }
  }

  return (
    <form className="card add-user" onSubmit={submit} aria-labelledby="add-title">
      <h2 id="add-title">Add a person</h2>
      <label className="field">
        Name
        <input value={name} autoComplete="off" required maxLength={80} onChange={(event) => setName(event.target.value)} />
      </label>
      <label className="field">
        Email
        <input type="email" value={email} autoComplete="off" required onChange={(event) => setEmail(event.target.value)} />
      </label>
      <label className="field">
        Role
        <select value={role} onChange={(event) => setRole(event.target.value as Role)}>
          {ROLES.map((value) => <option key={value} value={value}>{ROLE_LABEL[value]}</option>)}
        </select>
        <span className="help">{ROLE_HELP[role]}</span>
      </label>
      <label className="field">
        Temporary password
        <span className="password-field">
          <input value={password} autoComplete="off" required minLength={MIN_PASSWORD_LENGTH} spellCheck={false} onChange={(event) => setPassword(event.target.value)} />
          <button type="button" className="secondary" onClick={() => setPassword(generatePassword())}>Generate</button>
        </span>
        <span className="help">At least {MIN_PASSWORD_LENGTH} characters. You will see it once after saving.</span>
      </label>
      {error && <p role="alert" className="error-text">{error}</p>}
      <button type="submit" className="primary" disabled={busy}>{busy ? "Adding…" : "Add person"}</button>
    </form>
  );
}

type Pending = "deactivate" | "reset" | null;

function MemberRow({ user, isMe, onChanged, onPassword }: { user: User; isMe: boolean; onChanged: () => Promise<void>; onPassword: (password: string) => void }) {
  const [pending, setPending] = useState<Pending>(null);
  const [password, setPassword] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function run(change: { active?: boolean; password?: string }) {
    setBusy(true);
    setError(null);
    try {
      await updateUser(user.id, change);
      if (change.password) onPassword(change.password);
      setPending(null);
      await onChanged();
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "The change could not be saved");
    } finally {
      setBusy(false);
    }
  }

  return (
    <tr>
      <th scope="row">
        {user.displayName}{isMe && " (you)"}
        <span className="help">{user.email}</span>
      </th>
      <td>{ROLE_LABEL[user.role]}</td>
      <td><Chip tone={user.active ? "pass" : "neutral"}>{user.active ? "Active" : "Deactivated"}</Chip></td>
      <td>{formatTime(user.createdAt)}</td>
      <td>
        {pending === null && (
          <div className="actions">
            {!isMe && user.active && <button type="button" className="secondary" onClick={() => setPending("deactivate")}>Deactivate</button>}
            {!user.active && <button type="button" className="secondary" disabled={busy} onClick={() => run({ active: true })}>Reactivate</button>}
            <button type="button" className="secondary" onClick={() => { setPassword(generatePassword()); setPending("reset"); }}>Reset password</button>
          </div>
        )}
        {pending === "deactivate" && (
          <div className="actions" role="group" aria-label={`Deactivate ${user.displayName}`}>
            <span>Deactivate {user.displayName}? They are signed out at once.</span>
            <button type="button" className="danger" disabled={busy} onClick={() => run({ active: false })}>Yes, deactivate</button>
            <button type="button" className="secondary" onClick={() => setPending(null)}>Cancel</button>
          </div>
        )}
        {pending === "reset" && (
          <div className="actions" role="group" aria-label={`Reset password for ${user.displayName}`}>
            <input aria-label={`New temporary password for ${user.displayName}`} value={password} autoComplete="off" spellCheck={false} onChange={(event) => setPassword(event.target.value)} />
            <button type="button" className="primary" disabled={busy || password.length < MIN_PASSWORD_LENGTH} onClick={() => run({ password })}>Set password</button>
            <button type="button" className="secondary" onClick={() => setPending(null)}>Cancel</button>
          </div>
        )}
        {error && <p role="alert" className="error-text">{error}</p>}
      </td>
    </tr>
  );
}
