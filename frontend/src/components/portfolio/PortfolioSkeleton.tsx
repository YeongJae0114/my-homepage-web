import { Container } from "../common/Container";

/** Full-page skeleton shown while the lazy /portfolio chunk is downloading. */
export function PortfolioPageSkeleton() {
  return (
    <Container className="py-4 pb-28 md:py-10 lg:py-14" aria-busy="true" aria-label="포트폴리오 로딩 중">
      <div className="mb-6 flex items-center justify-between gap-4">
        <div className="grid gap-2">
          <div className="h-3 w-24 animate-pulse rounded bg-white/[0.06]" />
          <div className="h-7 w-48 animate-pulse rounded bg-white/[0.08]" />
        </div>
        <div className="h-9 w-24 animate-pulse rounded-lg bg-white/[0.06]" />
      </div>

      <div className="mb-6 hidden gap-3 border-b border-white/10 pb-3 md:flex">
        <div className="h-5 w-20 animate-pulse rounded bg-white/[0.08]" />
        <div className="h-5 w-20 animate-pulse rounded bg-white/[0.05]" />
        <div className="h-5 w-24 animate-pulse rounded bg-white/[0.05]" />
        <div className="h-5 w-20 animate-pulse rounded bg-white/[0.05]" />
      </div>

      <div className="grid gap-5">
        <div className="h-36 animate-pulse rounded-2xl border border-white/10 bg-white/[0.03]" />
        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
          <div className="h-24 animate-pulse rounded-xl border border-white/10 bg-white/[0.03]" />
          <div className="h-24 animate-pulse rounded-xl border border-white/10 bg-white/[0.03]" />
          <div className="h-24 animate-pulse rounded-xl border border-white/10 bg-white/[0.03]" />
          <div className="h-24 animate-pulse rounded-xl border border-white/10 bg-white/[0.03]" />
        </div>
        <div className="h-64 animate-pulse rounded-2xl border border-white/10 bg-white/[0.03]" />
      </div>
    </Container>
  );
}

/** Lightweight panel skeleton for lazy-loaded portfolio tabs and secondary cards. */
export function TabPanelSkeleton() {
  return (
    <div className="grid gap-4 rounded-2xl border border-white/10 bg-white/[0.02] p-5" aria-busy="true">
      <div className="flex items-center justify-between gap-3">
        <div className="h-5 w-36 animate-pulse rounded bg-white/[0.08]" />
        <div className="h-7 w-28 animate-pulse rounded-lg bg-white/[0.05]" />
      </div>
      <div className="h-32 animate-pulse rounded-xl bg-white/[0.03]" />
      <div className="grid gap-2 sm:grid-cols-2">
        <div className="h-16 animate-pulse rounded-xl bg-white/[0.03]" />
        <div className="h-16 animate-pulse rounded-xl bg-white/[0.03]" />
      </div>
    </div>
  );
}
