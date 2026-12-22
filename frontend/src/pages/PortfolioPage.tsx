import { lazy, Suspense, useState, type ReactNode } from "react";
import { useNavigate, useSearchParams } from "react-router-dom";
import { Container } from "../components/common/Container";
import { TabPanelSkeleton } from "../components/portfolio/PortfolioSkeleton";
import type { SettingsSection } from "../components/portfolio/SettingsHubPanel";
import { SummaryPanel } from "../components/portfolio/SummaryPanel";
import { useOwner } from "../hooks/useOwner";
import { useVisibleViewport } from "../hooks/useVisibleViewport";
import { logoutOwner } from "../services/authApi";
import { cn } from "../utils/cn";

const TransactionsPanel = lazy(() =>
  import("../components/portfolio/TransactionsPanel").then((m) => ({ default: m.TransactionsPanel })),
);
const AiReportPanel = lazy(() =>
  import("../components/portfolio/AiReportPanel").then((m) => ({ default: m.AiReportPanel })),
);
const SettingsHubPanel = lazy(() =>
  import("../components/portfolio/SettingsHubPanel").then((m) => ({ default: m.SettingsHubPanel })),
);
const AdvisorPopupModal = lazy(() =>
  import("../components/portfolio/AdvisorPopupModal").then((m) => ({ default: m.AdvisorPopupModal })),
);

type TabId = "summary" | "transactions" | "briefings" | "settings";

function DashboardIcon({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" className={className} aria-hidden="true">
      <path strokeLinecap="round" strokeLinejoin="round" d="M3.75 6A2.25 2.25 0 0 1 6 3.75h2.25A2.25 2.25 0 0 1 10.5 6v2.25a2.25 2.25 0 0 1-2.25 2.25H6a2.25 2.25 0 0 1-2.25-2.25V6ZM3.75 15.75A2.25 2.25 0 0 1 6 13.5h2.25a2.25 2.25 0 0 1 2.25 2.25V18a2.25 2.25 0 0 1-2.25 2.25H6A2.25 2.25 0 0 1 3.75 18v-2.25ZM13.5 6a2.25 2.25 0 0 1 2.25-2.25H18A2.25 2.25 0 0 1 20.25 6v2.25A2.25 2.25 0 0 1 18 10.5h-2.25a2.25 2.25 0 0 1-2.25-2.25V6ZM13.5 15.75a2.25 2.25 0 0 1 2.25-2.25H18a2.25 2.25 0 0 1 2.25 2.25V18A2.25 2.25 0 0 1 18 20.25h-2.25A2.25 2.25 0 0 1 13.5 18v-2.25Z" />
    </svg>
  );
}

function LedgerIcon({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" className={className} aria-hidden="true">
      <path strokeLinecap="round" strokeLinejoin="round" d="M7.5 21 3 16.5m0 0L7.5 12M3 16.5h13.5m0-13.5L21 7.5m0 0L16.5 12M21 7.5H7.5" />
    </svg>
  );
}

function BriefingIcon({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" className={className} aria-hidden="true">
      <path strokeLinecap="round" strokeLinejoin="round" d="M12 7.5h1.5m-1.5 3h1.5m-7.5 3h7.5m-7.5 3h7.5m3-9h3.375c.621 0 1.125.504 1.125 1.125V18a2.25 2.25 0 0 1-2.25 2.25M16.5 7.5V18a2.25 2.25 0 0 0 2.25 2.25M16.5 7.5V4.875c0-.621-.504-1.125-1.125-1.125H4.125C3.504 3.75 3 4.254 3 4.875V18a2.25 2.25 0 0 0 2.25 2.25h13.5M6 7.5h3v3H6v-3Z" />
    </svg>
  );
}

function SettingsIcon({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" className={className} aria-hidden="true">
      <path strokeLinecap="round" strokeLinejoin="round" d="M10.5 6h9.75M10.5 6a1.5 1.5 0 1 1-3 0m3 0a1.5 1.5 0 1 0-3 0M3.75 6H7.5m3 12h9.75m-9.75 0a1.5 1.5 0 0 1-3 0m3 0a1.5 1.5 0 0 0-3 0m-3.75 0H7.5m9-6h3.75m-3.75 0a1.5 1.5 0 0 1-3 0m3 0a1.5 1.5 0 0 0-3 0m-9.75 0h9.75" />
    </svg>
  );
}

function CoachSparkIcon({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.9" className={className} aria-hidden="true">
      <path
        strokeLinecap="round"
        strokeLinejoin="round"
        d="M9.813 15.904 9 18.75l-.813-2.846a4.5 4.5 0 0 0-3.09-3.09L2.25 12l2.846-.813a4.5 4.5 0 0 0 3.09-3.09L9 5.25l.813 2.846a4.5 4.5 0 0 0 3.09 3.09L15.75 12l-2.846.813a4.5 4.5 0 0 0-3.09 3.09Z"
      />
    </svg>
  );
}

const tabs: { id: TabId; label: string; shortLabel: string; icon: (cls: string) => ReactNode }[] = [
  { id: "summary", label: "📊 대시보드", shortLabel: "대시보드", icon: (c) => <DashboardIcon className={c} /> },
  { id: "transactions", label: "📝 거래 기록", shortLabel: "거래", icon: (c) => <LedgerIcon className={c} /> },
  { id: "briefings", label: "📰 브리핑 보관함", shortLabel: "브리핑", icon: (c) => <BriefingIcon className={c} /> },
  { id: "settings", label: "⚙️ 알림 · 설정", shortLabel: "설정", icon: (c) => <SettingsIcon className={c} /> },
];

export function PortfolioPage() {
  useVisibleViewport();
  const { refresh } = useOwner();
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const rawBriefingId = searchParams.get("briefing");
  const briefingId = rawBriefingId && /^\d+$/.test(rawBriefingId) ? Number(rawBriefingId) : 0;
  const initialReportId = Number.isSafeInteger(briefingId) && briefingId > 0 ? briefingId : undefined;
  const [tab, setTab] = useState<TabId>(initialReportId ? "briefings" : "summary");
  const [settingsSection, setSettingsSection] = useState<SettingsSection>("alerts");
  const [transactionAccountId, setTransactionAccountId] = useState<number | null>(null);
  const [openTxComposerNonce, setOpenTxComposerNonce] = useState(0);
  const [alertInstrumentId, setAlertInstrumentId] = useState<number | null>(null);
  const [coachOpen, setCoachOpen] = useState(false);
  const [coachLoaded, setCoachLoaded] = useState(false);
  const [coachPrompt, setCoachPrompt] = useState<string | null>(null);
  const [loggingOut, setLoggingOut] = useState(false);

  async function handleLogout() {
    setLoggingOut(true);
    try {
      await logoutOwner();
    } finally {
      await refresh();
      navigate("/", { replace: true });
    }
  }

  function selectTab(next: TabId) {
    setTab(next);
    window.scrollTo({ top: 0, behavior: "smooth" });
  }

  function openTransactions(accountId: number | null, autoOpenComposer = false) {
    setTransactionAccountId(accountId);
    if (autoOpenComposer) {
      setOpenTxComposerNonce((n) => n + 1);
    }
    selectTab("transactions");
  }

  function openSettings(section: SettingsSection, instrumentId?: number | null) {
    setSettingsSection(section);
    if (instrumentId !== undefined) {
      setAlertInstrumentId(instrumentId);
    }
    selectTab("settings");
  }

  function openCoach(prompt?: string) {
    if (prompt) {
      setCoachPrompt(prompt);
    }
    setCoachLoaded(true);
    setCoachOpen(true);
  }

  return (
    <Container className="py-4 pb-28 md:py-10 md:pb-24 lg:py-14">
      <meta name="robots" content="noindex, nofollow" />
      <link rel="manifest" href="/portfolio.webmanifest" />
      <link rel="apple-touch-icon" sizes="180x180" href="/portfolio-icons/apple-180.png" />
      {tab === "settings" && !window.matchMedia("(display-mode: standalone)").matches &&
        !(window.navigator as Navigator & { standalone?: boolean }).standalone && (
          <details className="mb-4 rounded-lg border border-white/10 p-3 text-sm text-zinc-300">
            <summary className="cursor-pointer">홈 화면에 추가</summary>
            <p className="mt-2">아이폰은 Safari 공유 메뉴에서 ‘홈 화면에 추가’를 선택하세요. 안드로이드는 Chrome 메뉴에서 ‘앱 설치’ 또는 ‘홈 화면에 추가’를 선택하세요.</p>
          </details>
        )}

      {/* Mobile Slim Header (< md) */}
      <div className="mb-4 flex items-center justify-between gap-3 md:hidden">
        <div className="flex items-center gap-2">
          <h1 className="text-lg font-semibold tracking-tight text-zinc-50">내 포트폴리오</h1>
          <span className="rounded-full border border-emerald-300/20 bg-emerald-300/10 px-2 py-0.5 font-mono text-[10px] font-medium text-emerald-200">
            OWNER
          </span>
        </div>
        <button
          type="button"
          onClick={handleLogout}
          disabled={loggingOut}
          className="rounded-lg border border-white/10 bg-white/[0.04] px-2.5 py-1.5 text-xs font-medium text-zinc-400 transition active:scale-95 hover:text-zinc-100 disabled:opacity-60"
        >
          {loggingOut ? "종료 중…" : "로그아웃"}
        </button>
      </div>

      {/* Desktop Header (>= md) */}
      <div className="mb-6 hidden flex-wrap items-end justify-between gap-4 md:flex">
        <div>
          <p className="font-mono text-xs font-semibold uppercase tracking-[0.18em] text-emerald-200">Owner only</p>
          <h1 className="mt-2 text-2xl font-semibold text-zinc-50 sm:text-3xl">Investment Portfolio</h1>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <button
            type="button"
            onClick={() => openCoach()}
            className="inline-flex items-center gap-1.5 rounded-lg border border-emerald-300/35 bg-emerald-300/15 px-3.5 py-2 text-sm font-medium text-emerald-100 transition hover:border-emerald-300/60 hover:bg-emerald-300/25"
          >
            <CoachSparkIcon className="h-4 w-4 text-emerald-300" />
            AI 투자 코치
          </button>
          <button
            type="button"
            onClick={handleLogout}
            disabled={loggingOut}
            className="rounded-lg border border-white/10 bg-white/[0.06] px-3.5 py-2 text-sm font-semibold text-zinc-50 transition hover:bg-white/10 disabled:opacity-60"
          >
            {loggingOut ? "Signing out…" : "Sign out"}
          </button>
        </div>
      </div>

      {/* Desktop Top Navigation Tabs (>= md) */}
      <nav className="mb-6 hidden gap-1 overflow-x-auto border-b border-white/10 md:flex" aria-label="Portfolio sections">
        {tabs.map((item) => (
          <button
            key={item.id}
            type="button"
            onClick={() => selectTab(item.id)}
            aria-current={tab === item.id ? "page" : undefined}
            className={cn(
              "-mb-px shrink-0 border-b-2 px-3.5 py-2.5 text-sm font-medium transition",
              tab === item.id ? "border-emerald-300 text-emerald-100" : "border-transparent text-zinc-400 hover:text-zinc-100",
            )}
          >
            {item.label}
          </button>
        ))}
      </nav>

      {tab === "summary" ? (
        <SummaryPanel
          onStart={() => openSettings("accounts")}
          onRecord={() => openTransactions(null, true)}
          onCreateAlert={(id) => openSettings("alerts", id)}
          onAskCoach={openCoach}
          onOpenBriefings={() => selectTab("briefings")}
        />
      ) : null}
      {tab === "transactions" ? (
        <Suspense fallback={<TabPanelSkeleton />}>
          <TransactionsPanel initialAccountId={transactionAccountId} openComposerNonce={openTxComposerNonce} />
        </Suspense>
      ) : null}
      {tab === "briefings" ? (
        <Suspense fallback={<TabPanelSkeleton />}>
          <AiReportPanel onOpenCoach={openCoach} initialReportId={initialReportId} />
        </Suspense>
      ) : null}
      {tab === "settings" ? (
        <Suspense fallback={<TabPanelSkeleton />}>
          <SettingsHubPanel
            initialSection={settingsSection}
            initialAlertInstrumentId={alertInstrumentId}
            onAddTransaction={(id) => openTransactions(id, true)}
          />
        </Suspense>
      ) : null}

      {/* Desktop Floating AI Coach Launcher (>= md) */}
      <button
        type="button"
        onClick={() => openCoach()}
        aria-label="AI 투자 코치 열기"
        className={cn(
          "fixed bottom-5 right-5 z-40 hidden items-center gap-2 rounded-full border border-emerald-300/35 bg-surface-900/90 px-4 py-2.5 text-sm font-medium text-emerald-100 shadow-[0_12px_40px_-8px_rgba(0,0,0,0.85),0_0_0_1px_rgba(52,211,153,0.12)] backdrop-blur-xl transition-all duration-200 hover:-translate-y-0.5 hover:border-emerald-300/60 hover:bg-surface-850 md:inline-flex",
          coachOpen ? "pointer-events-none scale-90 opacity-0" : "scale-100 opacity-100",
        )}
      >
        <span className="flex h-6 w-6 items-center justify-center rounded-full bg-emerald-300/20 text-emerald-300">
          <CoachSparkIcon className="h-3.5 w-3.5" />
        </span>
        <span>AI 코치</span>
      </button>

      {/* Mobile Thumb-Zone Fixed Bottom Tab Bar (< md) */}
      <nav
        aria-label="모바일 포트폴리오 하단 탭"
        className="fixed inset-x-0 bottom-0 z-40 border-t border-white/[0.1] bg-surface-950/[0.92] px-2 pb-[max(0.5rem,env(safe-area-inset-bottom))] pt-1.5 backdrop-blur-2xl md:hidden"
      >
        <div className="mx-auto grid max-w-md grid-cols-5 items-end gap-1">
          {tabs.slice(0, 2).map((item) => {
            const active = tab === item.id;
            return (
              <button
                key={item.id}
                type="button"
                onClick={() => selectTab(item.id)}
                aria-current={active ? "page" : undefined}
                className={cn(
                  "flex flex-col items-center justify-center gap-1 rounded-xl py-1.5 text-[11px] font-medium transition active:scale-95",
                  active ? "text-emerald-300" : "text-zinc-400",
                )}
              >
                {item.icon("h-5 w-5")}
                <span>{item.shortLabel}</span>
              </button>
            );
          })}

          {/* Center Docked AI Coach Action */}
          <button
            type="button"
            onClick={() => openCoach()}
            aria-label="AI 투자 코치 열기"
            className="flex flex-col items-center justify-center gap-1 py-1 text-[11px] font-semibold text-emerald-200 transition active:scale-95"
          >
            <span className="-mt-4 flex h-11 w-11 items-center justify-center rounded-2xl border border-emerald-300/50 bg-gradient-to-br from-emerald-300 to-cyan-300 text-surface-950 shadow-[0_8px_24px_-4px_rgba(52,211,153,0.45)]">
              <CoachSparkIcon className="h-5 w-5" />
            </span>
            <span>AI 코치</span>
          </button>

          {tabs.slice(2).map((item) => {
            const active = tab === item.id;
            return (
              <button
                key={item.id}
                type="button"
                onClick={() => selectTab(item.id)}
                aria-current={active ? "page" : undefined}
                className={cn(
                  "flex flex-col items-center justify-center gap-1 rounded-xl py-1.5 text-[11px] font-medium transition active:scale-95",
                  active ? "text-emerald-300" : "text-zinc-400",
                )}
              >
                {item.icon("h-5 w-5")}
                <span>{item.shortLabel}</span>
              </button>
            );
          })}
        </div>
      </nav>

      {coachLoaded ? (
        <Suspense fallback={null}>
          <AdvisorPopupModal
            open={coachOpen}
            initialPrompt={coachPrompt}
            onConsumeInitialPrompt={() => setCoachPrompt(null)}
            onClose={() => setCoachOpen(false)}
          />
        </Suspense>
      ) : null}
    </Container>
  );
}
