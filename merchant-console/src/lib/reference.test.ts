import { describe, expect, it } from "vitest";
import { MAX_REFERENCE_BYTES, referenceProblem } from "./reference";

const file = (type: string, size: number) => ({ name: "p", type, size });

describe("referenceProblem", () => {
  it("accepts JPEG, PNG and WebP up to the limit", () => {
    for (const type of ["image/jpeg", "image/png", "image/webp"]) expect(referenceProblem(file(type, 5))).toBeNull();
    expect(referenceProblem(file("image/png", MAX_REFERENCE_BYTES))).toBeNull();
  });

  it("rejects other types, empty files and oversized files", () => {
    expect(referenceProblem(file("image/svg+xml", 5))).toMatch(/not a JPEG, PNG or WebP/);
    expect(referenceProblem(file("", 5))).toMatch(/not a JPEG/);
    expect(referenceProblem(file("image/png", 0))).toMatch(/empty/);
    expect(referenceProblem(file("image/png", MAX_REFERENCE_BYTES + 1))).toMatch(/larger than 10 MB/);
  });
});
