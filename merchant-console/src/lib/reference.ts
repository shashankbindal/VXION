/** The reference photo never leaves the browser, so these limits only keep the page responsive. */
export const REFERENCE_TYPES = ["image/jpeg", "image/png", "image/webp"] as const;
export const MAX_REFERENCE_BYTES = 10 * 1024 * 1024;

/** A plain-language reason the file cannot be used, or null when it can. */
export function referenceProblem(file: Pick<File, "type" | "size" | "name">): string | null {
  if (!(REFERENCE_TYPES as readonly string[]).includes(file.type)) {
    return `"${file.name}" is not a JPEG, PNG or WebP image.`;
  }
  if (file.size === 0) return `"${file.name}" is empty.`;
  if (file.size > MAX_REFERENCE_BYTES) {
    return `"${file.name}" is larger than ${MAX_REFERENCE_BYTES / (1024 * 1024)} MB.`;
  }
  return null;
}
