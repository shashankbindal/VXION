import { screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { mockApi, renderSignedIn } from "@/test/api";
import { setUrl } from "@/test/navigation";
import { ClaimsWorkspace } from "./ClaimsWorkspace";

vi.mock("next/navigation", () => import("@/test/navigation"));

const frames = [
  { index: 1, url: "/x/1", sha256: "aa".repeat(32), offset_ms: 900, size_bytes: 40000 },
  { index: 2, url: "/x/2", sha256: "bb".repeat(32), offset_ms: 1800, size_bytes: 41000 },
  { index: 3, url: "/x/3", sha256: "cc".repeat(32), offset_ms: 2700, size_bytes: 42000 },
];

const claim = (over: Record<string, unknown> = {}) => ({
  id: "uuid-1",
  claim_id: "CLM-F",
  verdict: "CAPTURE_CHECKS_PASSED",
  signals: { spearman_rho: 0.5 },
  device: { model: "Test Device", os_version: "15" },
  received_at_utc: "2026-12-19T10:00:00Z",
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
  evidence_frames: frames,
  ...over,
});

beforeEach(() => setUrl("/claims"));
afterEach(() => vi.unstubAllGlobals());

describe("frame gallery", () => {
  it("labels every thumbnail with its position and signed time, keyframe first", async () => {
    mockApi([claim()]);
    renderSignedIn(<ClaimsWorkspace />);
    const gallery = (await screen.findByRole("heading", { name: "Frames from the sweep" })).closest("section") as HTMLElement;
    const buttons = within(gallery).getAllByRole("button");
    expect(buttons).toHaveLength(4);
    expect(buttons.map((b) => b.textContent)).toEqual([
      "frame 1 of 4 at 0.0 s",
      "frame 2 of 4 at 0.9 s",
      "frame 3 of 4 at 1.8 s",
      "frame 4 of 4 at 2.7 s",
    ]);
    const image = within(buttons[1] as HTMLElement).getByRole("img");
    expect(image).toHaveAttribute("alt", "Evidence frame for claim CLM-F, frame 2 of 4 at 0.9 s");
    expect(image.getAttribute("src")).toMatch(/\/api\/v1\/claims\/uuid-1\/frames\/1$/);
  });

  it("states the honest resolution limit and the signature coverage", async () => {
    mockApi([claim()]);
    renderSignedIn(<ClaimsWorkspace />);
    expect(await screen.findByText(/480 × 640 analysis frames/)).toBeInTheDocument();
    expect(screen.getByText(/covered by the capture signature/)).toBeInTheDocument();
  });

  it("does not claim signature coverage for a claim that failed verification", async () => {
    mockApi([claim({ verified: false, reason: "SIGNATURE_INVALID", signature_valid: false })]);
    renderSignedIn(<ClaimsWorkspace />);
    expect(await screen.findByText(/did not fully verify, so treat these frames as unconfirmed/)).toBeInTheDocument();
    expect(screen.queryByText(/covered by the capture signature/)).toBeNull();
  });

  it("is absent for a claim without extra frames", async () => {
    mockApi([claim({ evidence_frames: undefined })]);
    renderSignedIn(<ClaimsWorkspace />);
    await screen.findByRole("heading", { name: "CLM-F" });
    expect(screen.queryByRole("heading", { name: "Frames from the sweep" })).toBeNull();
  });

  it("opens an enlarged frame with the keyboard, steps through frames, and returns focus on Escape", async () => {
    mockApi([claim()]);
    const user = userEvent.setup();
    renderSignedIn(<ClaimsWorkspace />);
    const thumb = await screen.findByRole("button", { name: /frame 2 of 4/ });
    thumb.focus();
    await user.keyboard("{Enter}");
    const dialog = screen.getByRole("dialog", { name: "Enlarged frame 2 of 4 at 0.9 s" });
    expect(within(dialog).getByRole("button", { name: "Close" })).toHaveFocus();
    await user.keyboard("{ArrowRight}");
    expect(screen.getByRole("dialog", { name: "Enlarged frame 3 of 4 at 1.8 s" })).toBeInTheDocument();
    await user.keyboard("{ArrowLeft}{ArrowLeft}{ArrowLeft}");
    expect(screen.getByRole("dialog", { name: "Enlarged frame 4 of 4 at 2.7 s" })).toBeInTheDocument();
    await user.keyboard("{Escape}");
    expect(screen.queryByRole("dialog")).toBeNull();
    expect(thumb).toHaveFocus();
  });

  it("keeps Tab inside the open dialog", async () => {
    mockApi([claim()]);
    const user = userEvent.setup();
    renderSignedIn(<ClaimsWorkspace />);
    await user.click(await screen.findByRole("button", { name: /frame 1 of 4/ }));
    const dialog = screen.getByRole("dialog");
    await user.tab(); // Close -> wraps to Previous
    expect(within(dialog).getByRole("button", { name: "Previous frame" })).toHaveFocus();
    await user.tab({ shift: true });
    expect(within(dialog).getByRole("button", { name: "Close" })).toHaveFocus();
  });
});

describe("reference photo comparison", () => {
  const png = (name = "order.png", size = 1000, type = "image/png") => new File([new Uint8Array(size)], name, { type });

  function stubUrls() {
    let n = 0;
    const createObjectURL = vi.fn(() => `blob:ref-${++n}`);
    const revokeObjectURL = vi.fn();
    vi.stubGlobal("URL", Object.assign(URL, { createObjectURL, revokeObjectURL }));
    return { createObjectURL, revokeObjectURL };
  }

  async function open(over: Record<string, unknown> = {}) {
    mockApi([claim(over)]);
    const user = userEvent.setup({ applyAccept: false });
    const view = renderSignedIn(<ClaimsWorkspace />);
    await screen.findByRole("heading", { name: "Compare with order or catalogue photo" });
    return { user, view, input: screen.getByLabelText("Reference photo file") as HTMLInputElement };
  }

  it("says plainly that VIXION does not compare the photos and that nothing is uploaded", async () => {
    stubUrls();
    await open();
    expect(screen.getByText(/Reviewer aid\. VIXION does not compare these photos; you decide\./)).toBeInTheDocument();
    expect(screen.getByText(/never uploaded or stored/)).toBeInTheDocument();
    expect(screen.queryByText(/score|match(es|ing)? (found|result)/i)).toBeNull();
  });

  it("shows the local photo beside the keyframe and lets the reviewer switch frames", async () => {
    const { createObjectURL } = stubUrls();
    const { user, input } = await open();
    await user.upload(input, png());
    expect(createObjectURL).toHaveBeenCalledTimes(1);
    const reference = screen.getByAltText("Reference photo order.png, from your computer");
    expect(reference).toHaveAttribute("src", "blob:ref-1");
    const compare = screen.getByRole("heading", { name: "Compare with order or catalogue photo" }).closest("section") as HTMLElement;
    expect(within(compare).getByAltText(/Keyframe captured for claim CLM-F, frame 1 of 4 at 0\.0 s/)).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "frame 3 of 4 at 1.8 s", pressed: false }));
    expect(screen.getByRole("button", { name: "frame 3 of 4 at 1.8 s", pressed: true })).toBeInTheDocument();
    expect(within(compare).getByAltText("Evidence frame for claim CLM-F, frame 3 of 4 at 1.8 s")).toBeInTheDocument();
  });

  it("makes no network request for the photo", async () => {
    stubUrls();
    const { user, input } = await open();
    await screen.findByText("No decisions recorded yet."); // the audit trail has finished loading
    const fetchMock = globalThis.fetch as ReturnType<typeof vi.fn>;
    const before = fetchMock.mock.calls.length;
    await user.upload(input, png());
    expect(fetchMock.mock.calls.length).toBe(before);
  });

  it("revokes the previous object URL when the photo is replaced, removed, or the claim changes", async () => {
    const { revokeObjectURL } = stubUrls();
    const { user, input } = await open();
    await user.upload(input, png("a.png"));
    await user.upload(input, png("b.png"));
    expect(revokeObjectURL).toHaveBeenCalledWith("blob:ref-1");
    await user.click(screen.getByRole("button", { name: "Remove photo" }));
    expect(revokeObjectURL).toHaveBeenCalledWith("blob:ref-2");
    expect(screen.queryByAltText(/Reference photo/)).toBeNull();
  });

  it("revokes the object URL on unmount", async () => {
    const { revokeObjectURL } = stubUrls();
    const { user, input, view } = await open();
    await user.upload(input, png());
    view.unmount();
    expect(revokeObjectURL).toHaveBeenCalledWith("blob:ref-1");
  });

  it("rejects a file that is not an image, or is too large, with a plain message and no URL", async () => {
    const { createObjectURL } = stubUrls();
    const { user, input } = await open();
    await user.upload(input, png("notes.pdf", 10, "application/pdf"));
    expect(screen.getByRole("alert")).toHaveTextContent('"notes.pdf" is not a JPEG, PNG or WebP image.');
    await user.upload(input, png("huge.png", 10 * 1024 * 1024 + 1));
    expect(screen.getByRole("alert")).toHaveTextContent("larger than 10 MB");
    expect(createObjectURL).not.toHaveBeenCalled();
    expect(screen.queryByAltText(/Reference photo/)).toBeNull();
  });

  it("works for a claim with no extra frames, comparing against the keyframe only", async () => {
    stubUrls();
    const { user, input } = await open({ evidence_frames: undefined });
    await user.upload(input, png());
    expect(screen.getByRole("button", { name: "frame 1 of 1 at 0.0 s", pressed: true })).toBeInTheDocument();
  });
});
