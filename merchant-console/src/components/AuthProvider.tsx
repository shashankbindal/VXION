"use client";

import { createContext, useCallback, useContext, useEffect, useMemo, useState } from "react";
import { fetchMe, login, logout, setSessionEndedHandler, type User } from "@/lib/api";

type AuthState =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "signedOut"; expired: boolean }
  | { status: "signedIn"; user: User };

interface AuthContextValue {
  state: AuthState;
  signIn: (email: string, password: string) => Promise<void>;
  /** Resolves false (and stays signed in) when the server could not be told to end the session. */
  signOut: () => Promise<boolean>;
  retry: () => void;
}

const AuthContext = createContext<AuthContextValue | null>(null);

/** Knows who is signed in. The session itself is an HttpOnly cookie the page cannot read; this only asks the server. */
export function AuthProvider({ children }: { children: React.ReactNode }) {
  const [state, setState] = useState<AuthState>({ status: "loading" });
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    fetchMe(controller.signal).then(
      (user) => setState(user ? { status: "signedIn", user } : { status: "signedOut", expired: false }),
      (cause: unknown) => {
        if (controller.signal.aborted) return;
        setState({ status: "error", message: cause instanceof Error ? cause.message : "Unexpected error" });
      },
    );
    return () => controller.abort();
  }, [attempt]);

  useEffect(() => {
    // Any later request answered 401 means the session ended (8 hour limit, signed out elsewhere, or deactivated).
    setSessionEndedHandler(() => setState((now) => (now.status === "signedIn" ? { status: "signedOut", expired: true } : now)));
    return () => setSessionEndedHandler(null);
  }, []);

  const signIn = useCallback(async (email: string, password: string) => {
    setState({ status: "signedIn", user: await login(email, password) });
  }, []);

  const signOut = useCallback(async () => {
    try {
      await logout();
    } catch {
      return false;
    }
    setState({ status: "signedOut", expired: false });
    return true;
  }, []);

  const retry = useCallback(() => {
    setState({ status: "loading" });
    setAttempt((n) => n + 1);
  }, []);

  const value = useMemo(() => ({ state, signIn, signOut, retry }), [state, signIn, signOut, retry]);
  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export function useAuth(): AuthContextValue {
  const value = useContext(AuthContext);
  if (!value) throw new Error("useAuth must be used inside AuthProvider");
  return value;
}

/** For pages inside the shell, which only renders them once someone is signed in. */
export function useUser(): User {
  const { state } = useAuth();
  if (state.status !== "signedIn") throw new Error("useUser needs a signed-in user");
  return state.user;
}
