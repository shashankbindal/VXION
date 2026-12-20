import { Suspense } from "react";
import { ClaimsWorkspace } from "@/components/ClaimsWorkspace";

export default function Page() {
  return (
    <Suspense fallback={<p className="state">Loading claims…</p>}>
      <ClaimsWorkspace />
    </Suspense>
  );
}
