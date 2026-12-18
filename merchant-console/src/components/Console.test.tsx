import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
import { Console } from "./Console";

const claim = (id: string, over: Record<string, unknown> = {}) => ({
  id: `uuid-${id}`,
  claim_id: id,
  verdict: "RECAPTURE_SUSPECTED",
  signals: {
    spearman_rho: -0.2,
    roi_homography_residual: 0.4,
    depth_variance: 0.3,
    roi_keypoints: 55,
    inference_backend: "ONNX_CPU",
    latency_ms: 540,
  },
  device: { model: "Test Device", os_version: "15" },
  received_at_utc: "2026-12-19T10:00:00Z",
  nonce_ok: true,
  signature_valid: true,
  verified: true,
  reason: "OK",
  attestation: "present",
  attestation_security_level: "SOFTWARE",
  attestation_challenge_match: true,
  payload_sha256: "cd".repeat(32),
  tampered: false,
  image_url: "/x",
  ...over,
});

function mockApi(body: unknown, tamperStatus = 200) {
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      if (init?.method === "POST") return { ok: tamperStatus < 400, status: tamperStatus };
      return { ok: true, status: 200, json: async () => body };
    }),
  );
}

afterEach(() => vi.unstubAllGlobals());

describe("Console", () => {
  it("shows an empty state", async () => {
    mockApi([]);
    render(<Console />);
    expect(await screen.findByText(/No claims yet/)).toBeInTheDocument();
  });

  it("shows an error state when the verifier is down", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => { throw new TypeError("down"); }));
    render(<Console />);
    expect(await screen.findByRole("alert")).toHaveTextContent(/Cannot reach the verifier/);
  });

  it("renders the verdict, verification badge and selects another claim", async () => {
    mockApi([
      claim("CLM-NEW", { received_at_utc: "2026-12-19T11:00:00Z" }),
      claim("CLM-OLD", { verdict: "CAPTURE_CHECKS_PASSED", signature_valid: false, verified: false, reason: "SIGNATURE_INVALID" }),
    ]);
    render(<Console />);
    expect(await screen.findByRole("heading", { name: "CLM-NEW" })).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: /CLM-OLD/ }));
    expect(screen.getByRole("heading", { name: "CLM-OLD" })).toBeInTheDocument();
    expect(screen.getByText("Proceed to ordinary claim checks")).toBeInTheDocument();
    expect(screen.getByText("Signature does not match the payload")).toBeInTheDocument();
    expect(screen.getByText(/cdcdcdcdcdcd/)).toBeInTheDocument();
    expect(screen.getAllByText("SIGNATURE FAILED").length).toBeGreaterThan(0);
    expect(screen.getByRole("meter", { name: "ROI homography residual" })).toHaveAttribute("aria-valuenow", "0.4");
  });

  it("shows the developer label only for a labeled claim", async () => {
    mockApi([claim("CLM-LABELED", { capture_label: "screen_replay" }), claim("CLM-NORMAL")]);
    render(<Console />);
    await userEvent.click(await screen.findByRole("button", { name: /CLM-LABELED/ }));
    expect(screen.getByText("Dev label: screen_replay")).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: /CLM-NORMAL/ }));
    expect(screen.queryByText(/Dev label/)).toBeNull();
  });

  it("shows the signed capture check on a verified abstention", async () => {
    mockApi([claim("CLM-ABSTAIN", {
      verdict: "INSUFFICIENT_EVIDENCE",
      signals: {
        roi_homography_residual: 160,
        capture_diagnostics: {
          deciding_check: { id: "HOMOGRAPHY_SANITY", measured: "160 px", required: "100 px maximum" },
        },
      },
    })]);
    render(<Console />);
    expect(await screen.findByRole("heading", { name: "Signed capture diagnostics" })).toBeInTheDocument();
    expect(screen.getByText("homography sanity")).toBeInTheDocument();
    expect(screen.getByText("100 px maximum")).toBeInTheDocument();
  });

  it("keeps two submissions of one claim_id as separate rows", async () => {
    mockApi([claim("CLM-1", { id: "a" }), claim("CLM-1", { id: "b", received_at_utc: "2026-12-19T09:00:00Z" })]);
    render(<Console />);
    expect(await screen.findAllByRole("button", { name: /CLM-1/ })).toHaveLength(2);
  });

  it("hides the tamper control after the backend answers 404", async () => {
    mockApi([claim("CLM-1")], 404);
    render(<Console />);
    await userEvent.click(await screen.findByRole("button", { name: /Tamper 1 byte/ }));
    await waitFor(() => expect(screen.queryByRole("button", { name: /Tamper 1 byte/ })).not.toBeInTheDocument());
  });
});
