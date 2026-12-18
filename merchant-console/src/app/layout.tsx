import type { Metadata } from "next";
import "./globals.css";

export const metadata: Metadata = {
  title: "VIXION Merchant Review Console",
  description: "Review capture-check verdicts and cryptographic provenance for merchant damage claims.",
};

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="en">
      <body>{children}</body>
    </html>
  );
}
