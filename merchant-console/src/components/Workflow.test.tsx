import { act, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { fetchClaims } from "@/lib/api";
import { adminUser, mockApi, renderSignedIn, reviewerUser } from "@/test/api";
import { currentUrl, navigations, setUrl } from "@/test/navigation";
import { AppShell, breadcrumbs } from "./AppShell";
import { AuthProvider } from "./AuthProvider";
import { BrandMark } from "./BrandMark";
import { ClaimsWorkspace } from "./ClaimsWorkspace";
import { LoginForm } from "./LoginForm";
import { Overview } from "./Overview";
import { TeamPage } from "./TeamPage";

vi.mock("next/navigation", () => import("@/test/navigation"));

const claim = (id: string, over: Record<string, unknown> = {}) => ({
  id: `uuid-${id}`,
  claim_id: id,
  verdict: "RECAPTURE_SUSPECTED",
  signals: { spearman_rho: -0.2 },
  device: { model: "Test Device", os_version: "15" },
  received_at_utc: new Date().toISOString(),
  nonce_ok: true,
  signature_valid: true,
  verified: true,
  reason: "OK",
  attestation: "absent",
  attestation_security_level: null,
  attestation_challenge_match: null,
  payload_sha256: "cd".repeat(32),
  tampered: false,
  image_url: "/x",
  review_status: "NEW",
  ...over,
});

const review = (over: Record<string, unknown> = {}) => ({
  id: 1, claim_row_id: "uuid-CLM-1", decision: "STANDARD_REVIEW", note: "Looks flat", reviewer_id: "u-rev", reviewer_name: "Rita Reviewer",
  created_at_utc: "2026-12-19T10:30:00Z", ...over,
});

beforeEach(() => {
  setUrl("/claims");
  window.history.replaceState(null, "", "/");
});
afterEach(() => vi.unstubAllGlobals());

describe("review panel", () => {
  it("lets the reviewer choose, confirm, and then shows the new audit entry", async () => {
    const saved = review({ id: 2, decision: "ESCALATE", note: "Second opinion please" });
    const trail: unknown[] = [];
    const calls = mockApi([claim("CLM-1")], 200, {
      reviews: trail,
      routes: { "POST /api/v1/claims/uuid-CLM-1/reviews": () => { trail.unshift(saved); return { status: 201, body: saved }; } },
    });
    renderSignedIn(<ClaimsWorkspace />);
    const user = userEvent.setup();

    expect(await screen.findByText("No decisions recorded yet.")).toBeInTheDocument();
    const save = screen.getByRole("button", { name: "Review before saving" });
    expect(save).toBeDisabled(); // nothing chosen yet
    await user.click(screen.getByRole("radio", { name: /Escalate to a senior reviewer/ }));
    await user.type(screen.getByLabelText("Note (optional)"), "Second opinion please");
    expect(screen.getByText("21 / 500 characters")).toBeInTheDocument();
    await user.click(save);

    expect(screen.getByRole("group", { name: /Record “Escalate to a senior reviewer” for CLM-1\?/ })).toBeInTheDocument();
    expect(calls.some((c) => c.method === "POST")).toBe(false); // nothing is sent before confirming
    await user.click(screen.getByRole("button", { name: "Go back" }));
    expect(screen.getByLabelText("Note (optional)")).toHaveValue("Second opinion please"); // going back keeps the work
    await user.click(screen.getByRole("button", { name: "Review before saving" }));
    await user.click(screen.getByRole("button", { name: "Confirm and record" }));

    await waitFor(() => expect(screen.getByText(/Recorded: Escalate to a senior reviewer/)).toBeInTheDocument());
    expect(calls.find((c) => c.method === "POST")?.body).toEqual({ decision: "ESCALATE", note: "Second opinion please" });
    expect(await screen.findByText("Second opinion please", { selector: ".trail .note" })).toBeInTheDocument();
  });

  it("shows an error and keeps the choice when saving fails", async () => {
    mockApi([claim("CLM-1")], 200, { routes: { "POST /api/v1/claims/uuid-CLM-1/reviews": () => ({ status: 500 }) } });
    renderSignedIn(<ClaimsWorkspace />);
    const user = userEvent.setup();
    await user.click(await screen.findByRole("radio", { name: /Review by hand/ }));
    await user.click(screen.getByRole("button", { name: "Review before saving" }));
    await user.click(screen.getByRole("button", { name: "Confirm and record" }));
    expect(await screen.findByRole("alert")).toHaveTextContent(/could not be saved/);
    expect(screen.getByRole("button", { name: "Confirm and record" })).toBeEnabled();
  });

  it("lists the audit trail newest first with who and when, and shows the review status chip", async () => {
    mockApi([claim("CLM-1", { review_status: "IN_REVIEW", latest_review: review() })], 200, {
      reviews: [review({ id: 2 }), review({ id: 1, decision: "ESCALATE", note: "", reviewer_name: "Ada Admin" })],
    });
    renderSignedIn(<ClaimsWorkspace />);
    expect(await screen.findByText("Looks flat", { selector: ".trail .note" })).toBeInTheDocument();
    expect(screen.getAllByText("Review: In review")).toHaveLength(1);
    const entries = screen.getAllByRole("listitem").filter((li) => li.closest(".trail"));
    expect(entries).toHaveLength(2);
    expect(entries[0]).toHaveTextContent("Rita Reviewer");
    expect(entries[1]).toHaveTextContent("Ada Admin");
  });
});

describe("claims list controls", () => {
  const many = Array.from({ length: 30 }, (_, i) => claim(`CLM-${String(i).padStart(2, "0")}`, { received_at_utc: new Date(Date.now() - i * 60000).toISOString() }));

  it("pages the list and keeps the page in the address", async () => {
    mockApi(many);
    renderSignedIn(<ClaimsWorkspace />);
    expect(await screen.findByText("Showing 1–25 of 30")).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Next" }));
    expect(await screen.findByText("Showing 26–30 of 30")).toBeInTheDocument();
    expect(currentUrl()).toBe("/claims?page=2");
  });

  it("searches by claim id and filters by review status", async () => {
    mockApi([claim("CLM-AAA"), claim("CLM-BBB", { review_status: "DECIDED" })]);
    renderSignedIn(<ClaimsWorkspace />);
    await screen.findByRole("button", { name: /CLM-AAA/ });
    await userEvent.type(screen.getByLabelText("Search by claim ID"), "bbb");
    await waitFor(() => expect(screen.queryByRole("button", { name: /CLM-AAA/ })).toBeNull());
    expect(currentUrl()).toBe("/claims?q=bbb");
    await userEvent.click(screen.getByRole("button", { name: "Clear filters" }));
    await userEvent.selectOptions(screen.getByLabelText("Review status"), "NEW");
    await waitFor(() => expect(screen.queryByRole("button", { name: /CLM-BBB/ })).toBeNull());
    expect(screen.getByRole("button", { name: /CLM-AAA/ })).toBeInTheDocument();
  });

  it("opens the claim named in the address", async () => {
    setUrl("/claims?claim=uuid-CLM-BBB");
    mockApi([claim("CLM-AAA"), claim("CLM-BBB")]);
    renderSignedIn(<ClaimsWorkspace />);
    expect(await screen.findByRole("heading", { name: "CLM-BBB" })).toBeInTheDocument();
  });

  it("hides the demo tamper control from reviewers", async () => {
    mockApi([claim("CLM-1")], 200, { me: reviewerUser });
    renderSignedIn(<ClaimsWorkspace />);
    await screen.findByRole("heading", { name: "CLM-1" });
    expect(screen.queryByRole("button", { name: /Tamper 1 byte/ })).toBeNull();
  });
});

describe("overview", () => {
  it("puts the review queue first and counts by verdict and review status", async () => {
    mockApi([
      claim("CLM-OLD", { received_at_utc: new Date(Date.now() - 3600_000).toISOString() }),
      claim("CLM-NEW"),
      claim("CLM-OK", { verdict: "CAPTURE_CHECKS_PASSED" }),
      claim("CLM-DONE", { review_status: "DECIDED" }),
    ]);
    renderSignedIn(<Overview />);
    const queue = (await screen.findByRole("heading", { name: /Needs review/ })).closest("section") as HTMLElement;
    const names = within(queue).getAllByRole("link").map((a) => a.textContent);
    expect(names[0]).toContain("CLM-OLD"); // longest waiting first
    expect(names).toHaveLength(2);
    expect(screen.getByRole("link", { name: /3 Recapture suspected/ })).toHaveAttribute("href", "/claims?verdict=RECAPTURE_SUSPECTED");
    expect(screen.getByRole("link", { name: /1 Next step recorded/ })).toBeInTheDocument();
    expect(within(screen.getByRole("table")).getAllByRole("row")).toHaveLength(8); // header + seven days, counts as text
  });

  it("says plainly when nothing waits", async () => {
    mockApi([claim("CLM-OK", { verdict: "CAPTURE_CHECKS_PASSED" })]);
    renderSignedIn(<Overview />);
    expect(await screen.findByText("Nothing is waiting for a person right now.")).toBeInTheDocument();
  });
});

describe("sign-in", () => {
  it("shows the generic error, clears the password and keeps the email", async () => {
    mockApi([], 200, { me: null, routes: { "POST /api/v1/auth/login": () => ({ status: 401, body: { detail: "Invalid email or password", reason: "INVALID_CREDENTIALS" } }) } });
    render(<AuthProvider><LoginForm /></AuthProvider>);
    const user = userEvent.setup();
    await user.type(await screen.findByLabelText("Email"), "ada@example.test");
    await user.type(screen.getByLabelText("Password"), "wrong-password");
    await user.click(screen.getByRole("button", { name: "Sign in" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("The email or password is not correct.");
    expect(screen.getByLabelText("Password")).toHaveValue("");
    expect(screen.getByLabelText("Email")).toHaveValue("ada@example.test");
  });

  it("toggles password visibility, uses the right autocomplete hints and disables submit until filled", async () => {
    mockApi([], 200, { me: null });
    render(<AuthProvider><LoginForm /></AuthProvider>);
    const user = userEvent.setup();
    const password = await screen.findByLabelText("Password");
    expect(password).toHaveAttribute("type", "password");
    expect(password).toHaveAttribute("autocomplete", "current-password");
    expect(screen.getByLabelText("Email")).toHaveAttribute("autocomplete", "username");
    expect(screen.getByRole("button", { name: "Sign in" })).toBeDisabled();
    await user.click(screen.getByRole("button", { name: "Show password" }));
    expect(password).toHaveAttribute("type", "text");
    expect(screen.getByRole("button", { name: "Hide password" })).toHaveAttribute("aria-pressed", "true");
  });

  it("returns to the page the visitor came from", async () => {
    setUrl("/login?next=%2Fclaims%3Fclaim%3Dabc");
    mockApi([], 200, { me: null, routes: { "POST /api/v1/auth/login": () => ({ status: 200, body: adminUser }) } });
    render(<AuthProvider><LoginForm /></AuthProvider>);
    const user = userEvent.setup();
    await user.type(await screen.findByLabelText("Email"), "ada@example.test");
    await user.type(screen.getByLabelText("Password"), "correct-horse-battery");
    await user.click(screen.getByRole("button", { name: "Sign in" }));
    await waitFor(() => expect(navigations).toContain("/claims?claim=abc"));
  });

  it("explains an expired session", async () => {
    setUrl("/login?expired=1");
    mockApi([], 200, { me: null });
    render(<AuthProvider><LoginForm /></AuthProvider>);
    expect(await screen.findByRole("status")).toHaveTextContent(/session ended/);
  });
});

describe("demo account card", () => {
  const demo = { email: "demo@vixion.local", password: "Demo-pass-123456", note: "Demo workspace for evaluation. This account can review claims but not manage users. Do not enter real customer data." };

  it("shows the credentials, fills the form and copies each value with a spoken confirmation", async () => {
    mockApi([], 200, { me: null, demo });
    const user = userEvent.setup(); // installs a clipboard stub on navigator
    const log = vi.spyOn(console, "log");
    const error = vi.spyOn(console, "error");
    render(<AuthProvider><LoginForm /></AuthProvider>);
    expect(await screen.findByRole("heading", { name: "Demo account" })).toBeInTheDocument();
    expect(screen.getByText(demo.email)).toBeInTheDocument();
    expect(screen.getByText(demo.password)).toBeInTheDocument();
    expect(screen.getByText(/can review claims but not manage users/)).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Fill the form" }));
    expect(screen.getByLabelText("Email")).toHaveValue(demo.email);
    expect(screen.getByLabelText("Password")).toHaveValue(demo.password);

    await user.click(screen.getByRole("button", { name: "Copy password" }));
    expect(await screen.findByText("Password copied to the clipboard.")).toBeInTheDocument();
    expect(await navigator.clipboard.readText()).toBe(demo.password);
    await user.click(screen.getByRole("button", { name: "Copy email" }));
    expect(await screen.findByText("Email copied to the clipboard.")).toBeInTheDocument();
    expect(await navigator.clipboard.readText()).toBe(demo.email);

    for (const spy of [log, error]) expect(JSON.stringify(spy.mock.calls)).not.toContain(demo.password);
    log.mockRestore();
    error.mockRestore();
  });

  it("signs in directly with the demo account", async () => {
    setUrl("/login?next=%2Fclaims");
    const calls = mockApi([], 200, {
      me: null,
      demo,
      routes: { "POST /api/v1/auth/login": () => ({ status: 200, body: reviewerUser }) },
    });
    render(<AuthProvider><LoginForm /></AuthProvider>);
    await userEvent.click(await screen.findByRole("button", { name: "Sign in with demo account" }));
    await waitFor(() => expect(navigations).toContain("/claims"));
    expect(calls.find((call) => call.path === "/api/v1/auth/login")?.body).toEqual({
      email: demo.email, password: demo.password,
    });
  });

  it("shows a sign-in error if the demo credentials fail", async () => {
    mockApi([], 200, {
      me: null,
      demo,
      routes: { "POST /api/v1/auth/login": () => ({ status: 401, body: { reason: "INVALID_CREDENTIALS" } }) },
    });
    render(<AuthProvider><LoginForm /></AuthProvider>);
    await userEvent.click(await screen.findByRole("button", { name: "Sign in with demo account" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("The email or password is not correct.");
    expect(screen.getByRole("button", { name: "Sign in with demo account" })).toBeEnabled();
  });

  it("renders nothing and no error when the endpoint is a 404, malformed or unreachable", async () => {
    mockApi([], 200, { me: null });
    const { unmount } = render(<AuthProvider><LoginForm /></AuthProvider>);
    await screen.findByLabelText("Email");
    await waitFor(() => expect(vi.mocked(fetch)).toHaveBeenCalledWith(expect.stringContaining("/auth/demo"), expect.anything()));
    expect(screen.queryByText("Demo account")).not.toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
    unmount();

    mockApi([], 200, { me: null, demo: { email: "x" } });
    render(<AuthProvider><LoginForm /></AuthProvider>);
    await screen.findByLabelText("Email");
    await waitFor(() => expect(vi.mocked(fetch)).toHaveBeenCalledWith(expect.stringContaining("/auth/demo"), expect.anything()));
    expect(screen.queryByText("Demo account")).not.toBeInTheDocument();
  });
});

describe("app shell", () => {
  it("sends a visitor without a session to sign-in and remembers the page", async () => {
    setUrl("/claims?status=NEW");
    window.history.replaceState(null, "", "/claims?status=NEW"); // the shell reads the real address
    mockApi([], 200, { me: null });
    render(<AuthProvider><AppShell><p>secret page</p></AppShell></AuthProvider>);
    await waitFor(() => expect(currentUrl()).toBe("/login?next=%2Fclaims%3Fstatus%3DNEW"));
    expect(screen.queryByText("secret page")).toBeNull();
  });

  it("returns to sign-in, keeping the place, when a later request finds the session ended", async () => {
    setUrl("/claims?claim=uuid-CLM-1");
    window.history.replaceState(null, "", "/claims?claim=uuid-CLM-1");
    let alive = true;
    mockApi([], 200, {
      routes: { "GET /api/v1/claims": () => (alive ? { status: 200, body: [claim("CLM-1")] } : { status: 401, body: { reason: "NOT_AUTHENTICATED" } }) },
    });
    render(<AuthProvider><AppShell><p>page</p></AppShell></AuthProvider>);
    await screen.findByText("page");
    alive = false;
    await act(async () => { await fetchClaims().catch(() => undefined); });
    await waitFor(() => expect(currentUrl()).toBe("/login?next=%2Fclaims%3Fclaim%3Duuid-CLM-1&expired=1"));
  });

  it("offers a skip link, the user's name and role, and a working sign-out", async () => {
    setUrl("/");
    const calls = mockApi([], 200);
    render(<AuthProvider><AppShell><p>page</p></AppShell></AuthProvider>);
    expect(await screen.findByRole("link", { name: "Skip to main content" })).toHaveAttribute("href", "#main");
    expect(screen.getByRole("link", { name: "Team" })).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: /Ada Admin/ }));
    expect(screen.getByText("Role: Admin")).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Sign out" }));
    await waitFor(() => expect(calls.some((c) => c.method === "POST" && c.path === "/api/v1/auth/logout")).toBe(true));
    await waitFor(() => expect(currentUrl()).toBe("/login"));
  });

  it("hides Team from reviewers and builds the breadcrumb", async () => {
    setUrl("/");
    mockApi([], 200, { me: reviewerUser });
    render(<AuthProvider><AppShell><p>page</p></AppShell></AuthProvider>);
    await screen.findByRole("link", { name: "Claims" });
    expect(screen.queryByRole("link", { name: "Team" })).toBeNull();
    expect(breadcrumbs("/team")).toEqual([{ label: "Overview", href: "/" }, { label: "Team" }]);
    expect(breadcrumbs("/")).toEqual([{ label: "Overview" }]);
  });
});

describe("brand mark", () => {
  it("shows the logo mark beside the wordmark in the header, at no more than 1.5x its pixels", () => {
    const { container } = render(<BrandMark />);
    const mark = container.querySelector("img") as HTMLImageElement;
    expect(mark).toHaveAttribute("src", "/brand/logo-mark.png");
    expect(Number(mark.getAttribute("width"))).toBeLessThanOrEqual(478 * 1.5);
    expect(screen.getByText("VIXION")).toBeInTheDocument();
  });

  it("shows the large lockup, named VIXION, on the sign-in page", () => {
    render(<BrandMark variant="lockup" />);
    const lockup = screen.getByRole("img", { name: "VIXION" });
    expect(lockup).toHaveAttribute("src", "/brand/logo-lockup.png");
    expect(Number(lockup.getAttribute("width"))).toBeLessThanOrEqual(840 * 1.5);
  });
});

describe("team page", () => {
  const team = [{ ...adminUser }, { ...reviewerUser }, { ...reviewerUser, id: "u-gone", email: "gone@example.test", display_name: "Gone Person", active: false }];

  it("is for admins only", async () => {
    mockApi([], 200, { me: reviewerUser });
    renderSignedIn(<TeamPage />);
    expect(await screen.findByText(/Only admins can manage the team/)).toBeInTheDocument();
  });

  it("lists members, never offers to deactivate yourself, and shows a new password once", async () => {
    const created = { ...reviewerUser, id: "u-new", email: "new@example.test", display_name: "New Person" };
    const calls = mockApi([], 200, { users: team, routes: { "POST /api/v1/users": () => ({ status: 201, body: created }) } });
    renderSignedIn(<TeamPage />);
    const user = userEvent.setup();
    const rows = within(await screen.findByRole("table")).getAllByRole("row");
    expect(rows).toHaveLength(4);
    expect(within(rows[1] as HTMLElement).queryByRole("button", { name: "Deactivate" })).toBeNull(); // you
    expect(within(rows[2] as HTMLElement).getByRole("button", { name: "Deactivate" })).toBeInTheDocument();
    expect(within(rows[3] as HTMLElement).getByRole("button", { name: "Reactivate" })).toBeInTheDocument();

    await user.type(screen.getByLabelText("Name"), "New Person");
    await user.type(screen.getByLabelText("Email"), "new@example.test");
    const password = (screen.getByLabelText(/Temporary password/) as HTMLInputElement).value;
    expect(password).toHaveLength(16);
    await user.click(screen.getByRole("button", { name: "Add person" }));

    expect(await screen.findByRole("heading", { name: "Temporary password for New Person" })).toBeInTheDocument();
    expect(screen.getByText(password, { selector: "code" })).toBeInTheDocument();
    expect(calls.find((c) => c.method === "POST")?.body).toEqual({ email: "new@example.test", display_name: "New Person", role: "reviewer", password });
    await user.click(screen.getByRole("button", { name: "I have shared it, hide it" }));
    expect(screen.queryByText(password, { selector: "code" })).toBeNull();
  });

  it("asks before deactivating, then sends the change", async () => {
    const calls = mockApi([], 200, { users: team, routes: { "PATCH /api/v1/users/u-rev": () => ({ status: 200, body: { ...reviewerUser, active: false } }) } });
    renderSignedIn(<TeamPage />);
    const user = userEvent.setup();
    const row = (await screen.findAllByRole("row"))[2] as HTMLElement;
    await user.click(within(row).getByRole("button", { name: "Deactivate" }));
    expect(calls.some((c) => c.method === "PATCH")).toBe(false);
    await user.click(within(row).getByRole("button", { name: "Yes, deactivate" }));
    await waitFor(() => expect(calls.find((c) => c.method === "PATCH")?.body).toEqual({ active: false }));
  });

  it("resets a password and shows the new one once", async () => {
    const calls = mockApi([], 200, { users: team, routes: { "PATCH /api/v1/users/u-rev": () => ({ status: 200, body: reviewerUser }) } });
    renderSignedIn(<TeamPage />);
    const user = userEvent.setup();
    const row = (await screen.findAllByRole("row"))[2] as HTMLElement;
    await user.click(within(row).getByRole("button", { name: "Reset password" }));
    await user.click(within(row).getByRole("button", { name: "Set password" }));
    expect(await screen.findByRole("heading", { name: "Temporary password for Rita Reviewer" })).toBeInTheDocument();
    const sent = (calls.find((c) => c.method === "PATCH")?.body as { password: string }).password;
    expect(sent).toHaveLength(16);
    expect(screen.getByText(sent, { selector: "code" })).toBeInTheDocument();
  });
});
