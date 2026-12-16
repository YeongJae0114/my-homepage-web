import { useState } from "react";
import { useNavigate } from "react-router-dom";
import { Container } from "../components/common/Container";
import { AdvisorPopupModal } from "../components/portfolio/AdvisorPopupModal";
import { AiReportPanel } from "../components/portfolio/AiReportPanel";
import { SettingsHubPanel, type SettingsSection } from "../components/portfolio/SettingsHubPanel";
import { SummaryPanel } from "../components/portfolio/SummaryPanel";
import { TransactionsPanel } from "../components/portfolio/TransactionsPanel";
import { useOwner } from "../hooks/useOwner";
import { logoutOwner } from "../services/authApi";
import { cn } from "../utils/cn";

const tabs = [
  { id: "summary", label: "📊 대시보드" },
  { id: "transactions", label: "📝 거래 기록" },
  { id: "briefings", label: "📰 브리핑 보관함" },
  { id: "settings", label: "⚙️ 알림 · 설정" },
] as const;

type TabId = (typeof tabs)[number]["id"];

export function PortfolioPage() {
  const { refresh } = useOwner();
  const navigate = useNavigate();
  const [tab, setTab] = useState<TabId>("summary");
  const [settingsSection, setSettingsSection] = useState<SettingsSection>("alerts");
  const [transactionAccountId, setTransactionAccountId] = useState<number | null>(null);
  const [alertInstrumentId, setAlertInstrumentId] = useState<number | null>(null);
  const [coachOpen, setCoachOpen] = useState(false);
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

  function openTransactions(accountId: number | null) {
    setTransactionAccountId(accountId);
    setTab("transactions");
  }

  function openSettings(section: SettingsSection, instrumentId?: number | null) {
    setSettingsSection(section);
    if (instrumentId !== undefined) {
      setAlertInstrumentId(instrumentId);
    }
    setTab("settings");
  }

  function openCoach(prompt?: string) {
    if (prompt) {
      setCoachPrompt(prompt);
    }
    setCoachOpen(true);
  }

  return (
    <Container className="py-10 pb-24 sm:py-14">
      <meta name="robots" content="noindex, nofollow" />
      <div className="mb-6 flex flex-wrap items-end justify-between gap-4">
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
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" className="h-4 w-4 text-emerald-300" aria-hidden="true">
              <path
                strokeLinecap="round"
                strokeLinejoin="round"
                d="M9.813 15.904 9 18.75l-.813-2.846a4.5 4.5 0 0 0-3.09-3.09L2.25 12l2.846-.813a4.5 4.5 0 0 0 3.09-3.09L9 5.25l.813 2.846a4.5 4.5 0 0 0 3.09 3.09L15.75 12l-2.846.813a4.5 4.5 0 0 0-3.09 3.09Z"
              />
            </svg>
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

      <nav className="mb-6 flex gap-1 overflow-x-auto border-b border-white/10" aria-label="Portfolio sections">
        {tabs.map((item) => (
          <button
            key={item.id}
            type="button"
            onClick={() => setTab(item.id)}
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
          onRecord={() => openTransactions(null)}
          onCreateAlert={(id) => openSettings("alerts", id)}
          onAskCoach={openCoach}
          onOpenBriefings={() => setTab("briefings")}
        />
      ) : null}
      {tab === "transactions" ? <TransactionsPanel initialAccountId={transactionAccountId} /> : null}
      {tab === "briefings" ? <AiReportPanel onOpenCoach={openCoach} /> : null}
      {tab === "settings" ? (
        <SettingsHubPanel
          initialSection={settingsSection}
          initialAlertInstrumentId={alertInstrumentId}
          onAddTransaction={openTransactions}
        />
      ) : null}

      {/* Floating popup launcher — morphs cleanly away while the popup is open */}
      <button
        type="button"
        onClick={() => openCoach()}
        aria-label="AI 투자 코치 열기"
        className={cn(
          "fixed bottom-5 right-5 z-40 inline-flex items-center gap-2 rounded-full border border-emerald-300/35 bg-surface-900/90 px-4 py-2.5 text-sm font-medium text-emerald-100 shadow-[0_12px_40px_-8px_rgba(0,0,0,0.85),0_0_0_1px_rgba(52,211,153,0.12)] backdrop-blur-xl transition-all duration-200 hover:-translate-y-0.5 hover:border-emerald-300/60 hover:bg-surface-850",
          coachOpen ? "pointer-events-none scale-90 opacity-0" : "scale-100 opacity-100",
        )}
      >
        <span className="flex h-6 w-6 items-center justify-center rounded-full bg-emerald-300/20 text-emerald-300">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" className="h-3.5 w-3.5" aria-hidden="true">
            <path
              strokeLinecap="round"
              strokeLinejoin="round"
              d="M9.813 15.904 9 18.75l-.813-2.846a4.5 4.5 0 0 0-3.09-3.09L2.25 12l2.846-.813a4.5 4.5 0 0 0 3.09-3.09L9 5.25l.813 2.846a4.5 4.5 0 0 0 3.09 3.09L15.75 12l-2.846.813a4.5 4.5 0 0 0-3.09 3.09Z"
            />
          </svg>
        </span>
        <span>AI 코치</span>
      </button>

      <AdvisorPopupModal
        open={coachOpen}
        initialPrompt={coachPrompt}
        onConsumeInitialPrompt={() => setCoachPrompt(null)}
        onClose={() => setCoachOpen(false)}
      />
    </Container>
  );
}
