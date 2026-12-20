/* The logo files are small raster images served as-is, so next/image optimisation adds nothing here. */
/* eslint-disable @next/next/no-img-element */

/** The VIXION mark beside the wordmark (header), or the large lockup (sign-in). Sizes stay under 1.5x the source pixels. */
export function BrandMark({ variant = "header" }: { variant?: "header" | "lockup" }) {
  if (variant === "lockup") {
    return <img src="/brand/logo-lockup.png" alt="VIXION" width={252} height={218} className="brand-lockup" />;
  }
  return (
    <span className="brand-mark">
      <img src="/brand/logo-mark.png" alt="" width={28} height={30} className="brand-logo" />
      <span className="wordmark">VIXION</span>
    </span>
  );
}
