/** A tiny stand-in for next/navigation in component tests: the address lives in this module and `replace` changes it. */
import { useMemo, useSyncExternalStore } from "react";

let current = new URL("http://test/claims");
const listeners = new Set<() => void>();
export const navigations: string[] = [];

export function setUrl(path: string): void {
  current = new URL(path, "http://test");
  for (const listener of listeners) listener();
}

export const currentUrl = () => current.pathname + current.search;

function subscribe(listener: () => void) {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

const search = () => current.search;
const pathname = () => current.pathname;

export function useSearchParams(): URLSearchParams {
  const text = useSyncExternalStore(subscribe, search, search);
  return useMemo(() => new URLSearchParams(text), [text]);
}

export function usePathname(): string {
  return useSyncExternalStore(subscribe, pathname, pathname);
}

export function useRouter() {
  const go = (href: string) => {
    navigations.push(href);
    setUrl(href);
  };
  return useMemo(() => ({ replace: go, push: go }), []);
}
