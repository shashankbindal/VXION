import { render } from "@testing-library/react";
import { vi } from "vitest";
import { AuthProvider, useAuth } from "@/components/AuthProvider";

export const adminUser = { id: "u-admin", email: "ada@example.test", display_name: "Ada Admin", role: "admin", active: true, created_at_utc: "2026-12-01T09:00:00Z" };
export const reviewerUser = { ...adminUser, id: "u-rev", email: "rita@example.test", display_name: "Rita Reviewer", role: "reviewer" };

export interface Call {
  method: string;
  path: string;
  body: unknown;
}

interface Options {
  claims?: unknown;
  me?: unknown;
  users?: unknown[];
  reviews?: unknown[];
  tamperStatus?: number;
  /** What GET /api/v1/auth/demo returns; absent means the backend is not in demo mode (404). */
  demo?: unknown;
  /** Overrides for specific "METHOD /path" keys; return a status and body. */
  routes?: Record<string, (body: unknown) => { status: number; body?: unknown }>;
}

/** Stubs fetch with a small in-memory verifier. Every request is recorded in the returned `calls`. */
export function mockApi(claims: unknown, tamperStatus = 200, options: Omit<Options, "claims" | "tamperStatus"> = {}) {
  const config: Options = { me: adminUser, users: [], reviews: [], ...options, claims, tamperStatus };
  const calls: Call[] = [];
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      const path = url.replace(/^https?:\/\/[^/]+/, "").split("?")[0] ?? "";
      const method = init?.method ?? "GET";
      const body = typeof init?.body === "string" ? JSON.parse(init.body) : undefined;
      calls.push({ method, path, body });
      const respond = (status: number, payload?: unknown) => ({
        ok: status < 400,
        status,
        headers: new Headers(),
        json: async () => payload,
      });
      const override = config.routes?.[`${method} ${path}`];
      if (override) {
        const result = override(body);
        return respond(result.status, result.body);
      }
      if (path === "/api/v1/auth/demo") return config.demo === undefined ? respond(404, { detail: "not found" }) : respond(200, config.demo);
      if (path === "/api/v1/auth/me") return config.me === null ? respond(401, { detail: "sign in required", reason: "NOT_AUTHENTICATED" }) : respond(200, config.me);
      if (path === "/api/v1/users") return respond(200, config.users);
      if (path.endsWith("/reviews")) return respond(200, config.reviews);
      if (method === "POST") return respond(config.tamperStatus ?? 200);
      return respond(200, config.claims);
    }),
  );
  return calls;
}

function Gate({ children }: { children: React.ReactNode }) {
  const { state } = useAuth();
  return state.status === "signedIn" ? <>{children}</> : null;
}

/** Renders a page the way the shell does: only once the session check has found a signed-in user. */
export function renderSignedIn(ui: React.ReactElement) {
  return render(
    <AuthProvider>
      <Gate>{ui}</Gate>
    </AuthProvider>,
  );
}
