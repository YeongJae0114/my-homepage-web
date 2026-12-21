import type { ReactNode } from "react";
import { Navigate, useLocation } from "react-router-dom";
import { useOwner } from "../../hooks/useOwner";
import { Container } from "../common/Container";

/**
 * UX guard only: hides owner pages from visitors. The backend enforces access (401 on /api/portfolio/**).
 * Visitors go to "/" rather than "/owner" so the login path is not revealed.
 */
export function RequireOwner({ children }: { children: ReactNode }) {
  const { owner, loading } = useOwner();
  const { pathname, search } = useLocation();

  if (loading) {
    return (
      <Container className="py-20">
        <p className="text-sm text-zinc-500">Loading…</p>
      </Container>
    );
  }

  if (!owner) {
    const homeLaunch = pathname === "/portfolio" && new URLSearchParams(search).get("launch") === "home";
    return <Navigate to={homeLaunch ? "/owner" : "/"} replace />;
  }

  return children;
}
