import { screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { mockApi, renderSignedIn } from "@/test/api";
import { setUrl } from "@/test/navigation";
import { ClaimsWorkspace } from "./ClaimsWorkspace";

vi.mock("next/navigation", () => import("@/test/navigation"));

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

beforeEach(() => setUrl("/claims"));
afterEach(() => vi.unstubAllGlobals());

describe("ClaimsWorkspace", () => {
  it("shows an empty state", async () => {
    mockApi([]);
    renderSignedIn(<ClaimsWorkspace />);
    expect(await screen.findByText(/No claims yet/)).toBeInTheDocument();
  });

  it("shows an error state when the verifier is down", async () => {
    mockApi([], 200, { routes: { "GET /api/v1/claims": () => { throw new TypeError("down"); } } });
    renderSignedIn(<ClaimsWorkspace />);
    expect(await screen.findByRole("alert")).toHaveTextContent(/Cannot reach the verifier/);
  });

  it("renders the verdict, verification badge and selects another claim", async () => {
    mockApi([
      claim("CLM-NEW", { received_at_utc: "2026-12-19T11:00:00Z" }),
      claim("CLM-OLD", { verdict: "CAPTURE_CHECKS_PASSED", signature_valid: false, verified: false, reason: "SIGNATURE_INVALID" }),
    ]);
    renderSignedIn(<ClaimsWorkspace />);
    expect(await screen.findByRole("heading", { name: "CLM-NEW" })).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: /CLM-OLD/ }));
    expect(screen.getByRole("heading", { name: "CLM-OLD" })).toBeInTheDocument();
    expect(screen.getByText("Proceed to ordinary claim checks")).toBeInTheDocument();
    expect(screen.getAllByText("Signature does not match the payload").length).toBeGreaterThan(0);
    expect(screen.getByText(/cdcdcdcdcdcd/)).toBeInTheDocument();
    expect(screen.getAllByText("SIGNATURE FAILED").length).toBeGreaterThan(0);
    expect(screen.getByRole("meter", { name: "ROI homography residual" })).toHaveAttribute("aria-valuenow", "0.4");
  });

  it("shows the developer label only for a labeled claim", async () => {
    mockApi([claim("CLM-LABELED", { capture_label: "screen_replay" }), claim("CLM-NORMAL")]);
    renderSignedIn(<ClaimsWorkspace />);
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
    renderSignedIn(<ClaimsWorkspace />);
    expect(await screen.findByRole("heading", { name: "Signed capture diagnostics" })).toBeInTheDocument();
    expect(screen.getByText("Homography sanity")).toBeInTheDocument();
    expect(screen.getByText("100 px maximum")).toBeInTheDocument();
  });

  it("labels the movement numbers in plain language, each with its help text", async () => {
    mockApi([claim("CLM-SWING", {
      signals: {
        capture_diagnostics: {
          observed_horizontal_px: 11, compensated_horizontal_px: 61.2, translation_px: 179, gyro_rotation_deg: 22.2,
        },
      },
    })]);
    renderSignedIn(<ClaimsWorkspace />);
    const expected: [string, string][] = [
      ["Raw image movement", "11.0 px"],
      ["Sideways movement, rotation removed", "61.2 px"],
      ["Leftover movement after rotation removed", "179.0 px"],
      ["Total phone rotation", "22.2°"],
    ];
    for (const [label, value] of expected) {
      const term = (await screen.findByText(label, { exact: false, selector: "dt" })) as HTMLElement;
      expect(term.nextElementSibling).toHaveTextContent(value);
      expect(term.querySelector(".help")?.textContent?.length).toBeGreaterThan(20);
    }
  });

  it("omits the rotation-removed sideways row for claims signed before the field existed", async () => {
    mockApi([claim("CLM-OLD", { signals: { capture_diagnostics: { observed_horizontal_px: 54, translation_px: 130 } } })]);
    renderSignedIn(<ClaimsWorkspace />);
    expect(await screen.findByText("Raw image movement", { exact: false, selector: "dt" })).toBeInTheDocument();
    expect(screen.queryByText("Sideways movement, rotation removed", { exact: false })).toBeNull();
    expect(screen.queryByText("Total phone rotation", { exact: false })).toBeNull();
  });

  it("keeps two submissions of one claim_id as separate rows", async () => {
    mockApi([claim("CLM-1", { id: "a" }), claim("CLM-1", { id: "b", received_at_utc: "2026-12-19T09:00:00Z" })]);
    renderSignedIn(<ClaimsWorkspace />);
    expect(await screen.findAllByRole("button", { name: /CLM-1/ })).toHaveLength(2);
  });

  it("hides the tamper control after the backend answers 404", async () => {
    mockApi([claim("CLM-1")], 404);
    renderSignedIn(<ClaimsWorkspace />);
    await userEvent.click(await screen.findByRole("button", { name: /Tamper 1 byte/ }));
    await waitFor(() => expect(screen.queryByRole("button", { name: /Tamper 1 byte/ })).not.toBeInTheDocument());
  });
});

describe("ClaimsWorkspace review workflow", () => {
  it("shows the timeline and explanation", async () => {
    mockApi([claim("CLM-F", { signals: { roi_homography_residual: 2 } })]);
    renderSignedIn(<ClaimsWorkspace />);
    expect(await screen.findByRole("heading", { name: "Evidence timeline" })).toBeInTheDocument();
    expect(screen.getAllByRole("listitem").some((li) => li.textContent?.includes("Signature matches the payload"))).toBe(true);
    expect(screen.getByText(/decision stays with you/)).toBeInTheDocument();
  });

  it("shows real integrity steps, honest UNANCHORED wording, the full hash and readable new reasons", async () => {
    mockApi([claim("CLM-I", {
      attestation_trust: "UNANCHORED",
      integrity: {
        hash_algorithm: "SHA-256", payload_sha256: "cd".repeat(32), jpeg_sha256: "ee", telemetry_sha256: "ff", attestation_trust: "UNANCHORED",
        steps: [
          { id: "ATTESTATION_ANCHOR", status: "WARNING", reason: null, detail: "No Google roots configured" },
          { id: "SIGNATURE", status: "PASSED", reason: null, detail: null },
        ],
      },
      signals: { capture_diagnostics: { assessment_reason: "LOW_RELIEF_EVIDENCE", deciding_check: { id: "DEPTH_VETO", measured: "0.1", required: "0.24" } } },
    })]);
    renderSignedIn(<ClaimsWorkspace />);
    expect(await screen.findByText("Chain checked against Google's roots")).toBeInTheDocument();
    expect(screen.getByText("No Google roots configured")).toBeInTheDocument();
    expect(screen.getByText(/internally consistent, but it was not checked against Google's roots/)).toBeInTheDocument();
    expect(screen.getByText("cd".repeat(32))).toBeInTheDocument();
    expect(screen.getByText(/Too little depth to tell a flat picture/)).toBeInTheDocument();
    expect(screen.getByText(/Depth model cross-check/)).toBeInTheDocument();
  });

  it("filters by verdict from the summary strip and offers a way back", async () => {
    mockApi([claim("CLM-R"), claim("CLM-P", { verdict: "CAPTURE_CHECKS_PASSED" })]);
    renderSignedIn(<ClaimsWorkspace />);
    await screen.findByRole("button", { name: /CLM-R/ });
    await userEvent.click(screen.getByRole("button", { name: /Insufficient evidence/ }));
    expect(screen.getByText(/No claims match these filters/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Show all claims" }));
    expect(screen.getAllByRole("button", { name: /CLM-/ })).toHaveLength(2);
  });

  it("sorts oldest first on request", async () => {
    mockApi([claim("CLM-NEW", { received_at_utc: "2026-12-19T11:00:00Z" }), claim("CLM-OLD", { received_at_utc: "2026-12-19T08:00:00Z" })]);
    renderSignedIn(<ClaimsWorkspace />);
    await screen.findByRole("button", { name: /CLM-NEW/ });
    await userEvent.selectOptions(screen.getByLabelText("Sort by time"), "oldest");
    const rows = screen.getAllByRole("button", { name: /CLM-(NEW|OLD)/ });
    expect(rows[0]).toHaveTextContent("CLM-OLD");
  });

  it("exports the selected claim as JSON", async () => {
    mockApi([claim("CLM-X")]);
    const createObjectURL = vi.fn(() => "blob:x");
    vi.stubGlobal("URL", { createObjectURL, revokeObjectURL: vi.fn() });
    renderSignedIn(<ClaimsWorkspace />);
    await userEvent.click(await screen.findByRole("button", { name: "Export evidence (JSON)" }));
    expect(createObjectURL).toHaveBeenCalledTimes(1);
  });
});
