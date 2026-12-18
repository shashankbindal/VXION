"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { type Claim, fetchClaims } from "@/lib/api";

const POLL_INTERVAL_MS = 5000;

export interface ClaimsState {
  claims: Claim[];
  loading: boolean;
  error: string | null;
  refresh: () => Promise<void>;
}

/** Loads claims once, then polls. Keeps the last good list visible if a poll fails. */
export function useClaims(): ClaimsState {
  const [claims, setClaims] = useState<Claim[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const controller = useRef<AbortController | null>(null);

  const refresh = useCallback(async () => {
    controller.current?.abort();
    const current = new AbortController();
    controller.current = current;
    try {
      const next = await fetchClaims(current.signal);
      setClaims(next);
      setError(null);
    } catch (cause) {
      if (current.signal.aborted) return;
      setError(cause instanceof Error ? cause.message : "Unexpected error");
    } finally {
      if (!current.signal.aborted) setLoading(false);
    }
  }, []);

  useEffect(() => {
    // Deferred so the initial fetch is not a synchronous state update inside the effect.
    const first = setTimeout(refresh, 0);
    const timer = setInterval(refresh, POLL_INTERVAL_MS);
    return () => {
      clearTimeout(first);
      clearInterval(timer);
      controller.current?.abort();
    };
  }, [refresh]);

  return { claims, loading, error, refresh };
}
