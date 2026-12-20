"use client";

import Link from "next/link";
import { usePathname, useRouter } from "next/navigation";
import { useEffect } from "react";
import { loginPath } from "@/lib/session";
import { useAuth } from "./AuthProvider";
import { BrandMark } from "./BrandMark";
import { UserMenu } from "./UserMenu";

interface Crumb {
  label: string;
  href?: string;
}

const NAV = [
  { href: "/", label: "Overview", adminOnly: false },
  { href: "/claims", label: "Claims", adminOnly: false },
  { href: "/team", label: "Team", adminOnly: true },
];

/** The trail for the current page: always Overview first, then the section. */
export function breadcrumbs(pathname: string): Crumb[] {
  const section = NAV.find((item) => item.href !== "/" && pathname.startsWith(item.href));
  return section ? [{ label: "Overview", href: "/" }, { label: section.label }] : [{ label: "Overview" }];
}

/** Everything behind sign-in: checks the session, sends visitors without one to /login (remembering the page), and frames the page. */
export function AppShell({ children }: { children: React.ReactNode }) {
  const { state, retry } = useAuth();
  const pathname = usePathname();
  const router = useRouter();

  useEffect(() => {
    if (state.status === "signedOut") router.replace(loginPath(window.location.pathname + window.location.search, state.expired));
  }, [state, router]);

  if (state.status !== "signedIn") {
    return (
      <main className="login" id="main">
        {state.status === "error" ? (
          <div role="alert" className="login-card">
            <p className="error-text">{state.message}.</p>
            <button type="button" className="secondary" onClick={retry}>Try again</button>
          </div>
        ) : (
          <p className="muted" role="status">Checking your session…</p>
        )}
      </main>
    );
  }

  const { user } = state;
  const trail = breadcrumbs(pathname);
  return (
    <>
      <a className="skip-link" href="#main">Skip to main content</a>
      <header className="app-header">
        <div className="brand">
          <BrandMark />
          <span className="product">Merchant Review Console</span>
        </div>
        <nav aria-label="Main" className="main-nav">
          <ul>
            {NAV.filter((item) => !item.adminOnly || user.role === "admin").map((item) => {
              const current = item.href === "/" ? pathname === "/" : pathname.startsWith(item.href);
              return (
                <li key={item.href}>
                  <Link href={item.href} aria-current={current ? "page" : undefined}>{item.label}</Link>
                </li>
              );
            })}
          </ul>
        </nav>
        <UserMenu />
      </header>
      <nav aria-label="Breadcrumb" className="breadcrumb">
        <ol>
          {trail.map((crumb, index) => (
            <li key={crumb.label}>
              {crumb.href && index < trail.length - 1 ? <Link href={crumb.href}>{crumb.label}</Link> : <span aria-current="page">{crumb.label}</span>}
            </li>
          ))}
        </ol>
      </nav>
      <main id="main" tabIndex={-1} className="page">{children}</main>
      <footer className="app-footer">VIXION supports the reviewer. The reviewer decides.</footer>
    </>
  );
}
