import { lazy, Suspense, useCallback, useMemo, useState } from "react";
import { usePortfolioErrorHandler, usePortfolioResource } from "../../hooks/usePortfolioResource";
import {
  portfolioApi,
  type AssetClass,
  type AttributionPeriod,
  type Dashboard,
  type Holding,
  type HistoryRange,
  type Region,
  type ReportGroup,
} from "../../services/portfolioApi";
import { MetricCard } from "../common/MetricCard";
import { cn } from "../../utils/cn";
import { AttributionPanel } from "./AttributionPanel";
import { AllocationDonut, NetWorthChart, type DonutSlice } from "./charts";
import {
  ATTRIBUTION_PERIODS,
  earnedIn,
  sessionLabel,
  accountTypeLabels,
  assetClassLabels,
  assetGroupLabels,
  decimalHintNumber,
  formatKrw,
  formatNumber,
  formatPercent,
  formatUsd,
  profitClassName,
  regionLabels,
} from "./labels";
import { EmptyState, FormMessage, GroupSwitch, Panel } from "./fields";
import { TabPanelSkeleton } from "./PortfolioSkeleton";
import { CashBalances } from "./CashBalances";
import { EconomyPanel } from "./EconomyPanel";
import { UpcomingEvents } from "./StockEventOverview";

const CashflowIsaPanel = lazy(() => import("./CashflowIsaPanel").then((m) => ({ default: m.CashflowIsaPanel })));
const WatchlistRadarPanel = lazy(() => import("./WatchlistRadarPanel").then((m) => ({ default: m.WatchlistRadarPanel })));
const InstrumentInsightModal = lazy(() =>
  import("./InstrumentInsightModal").then((m) => ({ default: m.InstrumentInsightModal })),
);

function collectedTime(value: string | null) {
  if (!value) return "없음";
  return `${new Date(value).toLocaleString("ko-KR", { timeZone: "Asia/Seoul", month: "numeric", day: "numeric", hour: "2-digit", minute: "2-digit", hour12: false })} KST`;
}

const DASHBOARD_GROUPS: { id: ReportGroup; label: string }[] = [
  { id: "MINE", label: "💼 내 주식" },
  { id: "MARKET", label: "🌐 시장" },
];
const MASK = "₩•••••";
const RANGES: HistoryRange[] = ["1M", "3M", "6M", "1Y", "ALL"];
const DONUT_VIEWS = [
  { id: "group", label: "자산군" },
  { id: "region", label: "지역" },
  { id: "currency", label: "통화" },
  { id: "assetClass", label: "기초자산" },
] as const;
type DonutView = (typeof DONUT_VIEWS)[number]["id"];

/** Group view covers every asset; the exposure views cover securities only (look-through of ETFs). */
function slicesFor(data: Dashboard, view: DonutView): DonutSlice[] {
  if (view === "group") {
    return data.allocation.map((item) => ({ key: item.group, label: assetGroupLabels[item.group], amount: item.amount, weightPercent: item.weightPercent }));
  }
  const items = view === "region" ? data.exposure.byRegion : view === "currency" ? data.exposure.byCurrency : data.exposure.byAssetClass;
  return items.map((item) => ({
    key: item.key,
    label:
      view === "region"
        ? regionLabels[item.key as Region] ?? item.key
        : view === "assetClass"
          ? assetClassLabels[item.key as AssetClass] ?? item.key
          : item.key === "MULTI"
            ? "복수 통화"
            : item.key,
    amount: item.amount,
    weightPercent: item.weightPercent,
  }));
}

function SegmentedControl<T extends string>({ options, value, onChange }: { options: readonly { id: T; label: string }[]; value: T; onChange: (value: T) => void }) {
  return (
    <div className="no-scrollbar flex max-w-full overflow-x-auto rounded-lg border border-white/10 p-0.5 text-xs">
      {options.map((option) => (
        <button
          key={option.id}
          type="button"
          aria-pressed={value === option.id}
          className={cn(
            "shrink-0 rounded-md px-2.5 py-1.5 sm:py-1 transition",
            value === option.id ? "bg-white/10 font-medium text-zinc-50" : "text-zinc-400 hover:text-zinc-100",
          )}
          onClick={() => onChange(option.id)}
        >
          {option.label}
        </button>
      ))}
    </div>
  );
}

function EyeIcon({ hidden, className }: { hidden: boolean; className?: string }) {
  return hidden ? (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" className={className} aria-hidden="true">
      <path strokeLinecap="round" strokeLinejoin="round" d="M3.98 8.223A10.477 10.477 0 0 0 1.934 12C3.226 16.338 7.244 19.5 12 19.5c.993 0 1.953-.138 2.863-.395M6.228 6.228A10.451 10.451 0 0 1 12 4.5c4.756 0 8.773 3.162 10.065 7.498a10.522 10.522 0 0 1-4.293 5.774M6.228 6.228 3 3m3.228 3.228 3.65 3.65m7.894 7.894L21 21m-3.228-3.228-3.65-3.65m0 0a3 3 0 1 0-4.243-4.243m4.242 4.242L9.88 9.88" />
    </svg>
  ) : (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" className={className} aria-hidden="true">
      <path strokeLinecap="round" strokeLinejoin="round" d="M2.036 12.322a1.012 1.012 0 0 1 0-.639C3.423 7.51 7.36 4.5 12 4.5c4.638 0 8.573 3.007 9.963 7.178.07.207.07.431 0 .639C20.577 16.49 16.64 19.5 12 19.5c-4.638 0-8.573-3.007-9.963-7.178Z" />
      <path strokeLinecap="round" strokeLinejoin="round" d="M15 12a3 3 0 1 1-6 0 3 3 0 0 1 6 0Z" />
    </svg>
  );
}

function RefreshIcon({ spinning, className }: { spinning?: boolean; className?: string }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" className={cn(className, spinning && "animate-spin")} aria-hidden="true">
      <path strokeLinecap="round" strokeLinejoin="round" d="M16.023 9.348h4.992v-.001M2.985 19.644v-4.992m0 0h4.992m-4.993 0 3.181 3.183a8.25 8.25 0 0 0 13.803-3.7M4.031 9.865a8.25 8.25 0 0 1 13.803-3.7l3.181 3.182m0-4.991v4.99" />
    </svg>
  );
}

/** What the stock and the exchange rate each did to a US holding. Buy fees count toward the average rate. */
function FxSplit({ holding }: { holding: Holding }) {
  const boughtAt = holding.costKrw / (holding.avgPriceLocal * holding.quantity);
  const now = holding.marketValueKrw / (holding.closePrice * holding.quantity);
  return (
    <span className="block font-mono text-xs tabular-nums text-zinc-500">
      주가 {formatKrw(holding.priceEffect)} · 환율 {formatKrw(holding.fxEffect)} ({formatNumber(boughtAt)} → {formatNumber(now)})
    </span>
  );
}

/** What the shown period is called: on a day without a market it is the last market day, before a new month's first one the old month. */
function periodName(period: AttributionPeriod, data: Dashboard | null | undefined): string {
  const name = ATTRIBUTION_PERIODS.find((p) => p.id === period)?.shortLabel ?? "오늘";
  const attribution = data?.attribution;
  if (!data || attribution?.period !== period) return name;
  if (attribution.sessionNotice) {
    return period === "1Y" ? `${attribution.asOfDate.slice(0, 4)}년` : `${Number(attribution.asOfDate.slice(5, 7))}월`;
  }
  const inTotal = data.holdings.filter((h) => h.dayChange && h.dayChange.lastSessionKrw == null && h.priceDate);
  if (period !== "1D" || inTotal.length === 0 || inTotal.some((h) => h.dayChange?.label === "오늘")) return name;
  return sessionLabel(inTotal.map((h) => h.priceDate ?? "").sort().at(-1) ?? "");
}

/** Markets whose last day ended before the base date: their gain stands beside the total, never in it. */
function sessionsOutsideTotal(holdings: Holding[]) {
  return ["국내", "미국"].flatMap((market) => {
    const own = holdings.filter((h) => (h.market === "KRX") === (market === "국내") && h.priceDate);
    const latest = own.map((h) => h.priceDate ?? "").sort().at(-1);
    const counted = own.filter((h) => h.priceDate === latest && h.dayChange?.lastSessionKrw != null);
    return counted.length === 0
      ? []
      : [{ market, label: counted[0].dayChange?.label ?? "", gain: counted.reduce((sum, h) => sum + (h.dayChange?.lastSessionKrw ?? 0), 0) }];
  });
}

type SummaryPanelProps = {
  onStart: () => void;
  onRecord: () => void;
  onCreateAlert?: (instrumentId: number) => void;
  onAskCoach?: (prompt?: string) => void;
  onOpenBriefings?: () => void;
};

const loadLatestReports = () => portfolioApi.getAiReports();

export function SummaryPanel({ onStart, onRecord, onCreateAlert, onAskCoach, onOpenBriefings }: SummaryPanelProps) {
  const [group, setGroup] = useState<ReportGroup>("MINE");
  const [range, setRange] = useState<HistoryRange>("1Y");
  const [period, setPeriod] = useState<AttributionPeriod>("1D");
  const [holdingMetricView, setHoldingMetricView] = useState<"cumulative" | "period">("cumulative");
  const [donutView, setDonutView] = useState<DonutView>("group");
  const [holdingAccountFilter, setHoldingAccountFilter] = useState<number | "ALL">("ALL");
  const [showFreshnessDetail, setShowFreshnessDetail] = useState(false);
  const [insightInstrumentId, setInsightInstrumentId] = useState<number | null>(null);
  const { data: recentReports } = usePortfolioResource(loadLatestReports);
  const loadDashboard = useCallback(async () => {
    const [dashboard, integrations] = await Promise.all([
      portfolioApi.getDashboard(range, period),
      portfolioApi.getIntegrations(),
    ]);
    return { ...dashboard, integrations };
  }, [range, period]);
  const { data, error, loading, reload } = usePortfolioResource(loadDashboard, 60_000);
  const handleError = usePortfolioErrorHandler();
  const [syncing, setSyncing] = useState(false);
  const [syncFeedback, setSyncFeedback] = useState<{ error?: string; success?: string }>({});
  const [hidden, setHidden] = useState(() => {
    try {
      return localStorage.getItem("portfolio.hideAmounts") === "1";
    } catch {
      return false;
    }
  });
  const [showDecimals, setShowDecimals] = useState(() => {
    try {
      return localStorage.getItem("portfolio.showDecimals") === "1";
    } catch {
      return false;
    }
  });

  const [inDollars, setInDollars] = useState(() => {
    try {
      return localStorage.getItem("portfolio.usd") === "1";
    } catch {
      return false;
    }
  });

  function toggleDollars() {
    setInDollars((value) => {
      try {
        localStorage.setItem("portfolio.usd", value ? "0" : "1");
      } catch {
        // storage unavailable: toggle still works for this visit
      }
      return !value;
    });
  }

  function toggleDecimals() {
    setShowDecimals((value) => {
      try {
        localStorage.setItem("portfolio.showDecimals", value ? "0" : "1");
      } catch {
        // storage unavailable: toggle still works for this visit
      }
      return !value;
    });
  }

  const holdingAccounts = useMemo(() => {
    if (!data) return [];
    const seen = new Map<number, string>();
    for (const h of data.holdings) {
      if (!seen.has(h.accountId)) {
        seen.set(h.accountId, h.accountName);
      }
    }
    return Array.from(seen.entries()).map(([id, name]) => ({ id, name }));
  }, [data]);

  const filteredHoldings = useMemo(() => {
    if (!data) return [];
    if (holdingAccountFilter === "ALL") return data.holdings;
    return data.holdings.filter((h) => h.accountId === holdingAccountFilter);
  }, [data, holdingAccountFilter]);

  function toggleHidden() {
    setHidden((value) => {
      try {
        localStorage.setItem("portfolio.hideAmounts", value ? "0" : "1");
      } catch {
        // storage unavailable: the toggle still works for this visit
      }
      return !value;
    });
  }

  async function handleRefreshMarketData() {
    setSyncing(true);
    setSyncFeedback({});
    try {
      const notes: string[] = [];
      if (data?.integrations.kis.configured) {
        const result = await portfolioApi.syncPrices("ALL", false);
        notes.push(`시세 ${result.savedCount}건 갱신${result.failedCount > 0 ? ` (실패 ${result.failedCount}건)` : ""}`);
      }
      if (data?.integrations.kexim.configured) {
        const fx = await portfolioApi.syncFxRates(false);
        if (fx.targetCount > 0) {
          notes.push(fx.message);
        }
      }
      await reload();
      if (notes.length > 0) {
        setSyncFeedback({ success: notes.join(" · ") });
      }
    } catch (syncError) {
      setSyncFeedback({ error: handleError(syncError) });
    } finally {
      setSyncing(false);
    }
  }

  const periodLabel = periodName(period, data);
  const money = (value: number | null | undefined) => (hidden ? MASK : formatKrw(value));
  const changeMoney = (value: number | null | undefined) => (!hidden && value != null && value > 0 ? `+${money(value)}` : money(value));

  /** No market day of this stock inside the period, so its 0% would only say that the market was closed. */
  const waitsForMarket = (holding: Holding) =>
    !holding.periodChangeKrw && holding.priceDate != null && data?.attribution != null && holding.priceDate <= data.attribution.baseDate;

  /** Value and total profit of one holding, in dollars for a US stock when the switch says so. */
  const shown = (holding: Holding, showPeriod: boolean) => {
    if (inDollars && !showPeriod && holding.tradingCurrency === "USD") {
      const profit = holding.quantity * (holding.closePrice - holding.avgPriceLocal);
      return {
        value: hidden ? "$•••••" : formatUsd(holding.quantity * holding.closePrice),
        profit,
        profitText: hidden ? "$•••••" : `${profit > 0 ? "+" : ""}${formatUsd(profit)}`,
        rate: (holding.closePrice / holding.avgPriceLocal - 1) * 100,
      };
    }
    const profit = showPeriod ? holding.periodChangeKrw ?? 0 : holding.unrealizedProfit;
    const waiting = showPeriod && waitsForMarket(holding);
    return {
      value: money(holding.marketValueKrw),
      profit,
      profitText: waiting ? "장 전" : changeMoney(profit),
      rate: waiting ? null : showPeriod ? holding.periodReturnRate ?? null : holding.returnRate,
    };
  };

  /** The small one-day line of a holding. A US day that already ended is named on its own, apart from today's exchange rate. */
  const dayLines = (holding: Holding, showPeriod: boolean) => {
    const day = holding.dayChange;
    const current = { label: day?.label ?? periodLabel, change: holding.periodChangeKrw, rate: holding.periodReturnRate ?? null };
    if (!day && !showPeriod && waitsForMarket(holding)) {
      return [{ label: `${periodLabel} 장 전`, change: null, rate: null }];
    }
    if (day?.lastSessionKrw == null) {
      return showPeriod || current.change == null ? [] : [current];
    }
    const last = { label: day.label, change: day.lastSessionKrw, rate: day.lastSessionRate };
    return showPeriod || !current.change ? [last] : [last, { ...current, label: day.sinceLabel ?? periodLabel, rate: null }];
  };

  if (loading && !data) {
    return <p className="py-6 text-sm text-zinc-500">불러오는 중…</p>;
  }
  if (!data) {
    return <FormMessage error={error} />;
  }

  const empty = data.accounts.length === 0;
  const { summary, performance, attribution } = data;
  const outside = sessionsOutsideTotal(data.holdings);
  // With only one market in the total, say which one.
  const totalMarket = outside.length === 1 && periodLabel.endsWith("장") ? (outside[0].market === "국내" ? " (미국)" : " (국내)") : "";
  // Only what the investments earned. Money put in, taken out or traded is listed in AttributionPanel.
  const periodGain = attribution?.investmentGain ?? summary.dayChange?.investmentGain ?? null;
  const canSyncMarket = data.integrations.kis.configured || data.integrations.kexim.configured;
  const latestBrief = recentReports?.find((r) => r.status === "READY" && r.headline);

  return (
    <div className="touch-targets grid gap-4 sm:gap-6">
      {/* Feedback messages */}
      {error ? <FormMessage error={`갱신하지 못해 이전 값을 표시합니다. ${error}`} /> : null}
      <FormMessage error={syncFeedback.error} success={syncFeedback.success} />

      <GroupSwitch label="대시보드 구분" options={DASHBOARD_GROUPS} value={group} onChange={setGroup} />

      {group === "MARKET" ? (
        <>
          <EconomyPanel />

          {/* Latest Coach Briefing Compact Strip */}
          {latestBrief ? (
            <div
              onClick={onOpenBriefings}
              role="button"
              tabIndex={0}
              onKeyDown={(e) => {
                if (e.key === "Enter" || e.key === " ") {
                  e.preventDefault();
                  onOpenBriefings?.();
                }
              }}
              className="flex cursor-pointer items-center justify-between gap-3 rounded-xl border border-emerald-300/20 bg-emerald-300/[0.05] px-3.5 py-3 text-xs transition hover:border-emerald-300/35 hover:bg-emerald-300/[0.08] sm:px-4"
            >
              <div className="min-w-0 flex-1">
                <span className="font-semibold text-emerald-200">
                  {latestBrief.reportType === "MORNING_BRIEF"
                    ? "🇺🇸 최근 미장 브리핑"
                    : latestBrief.reportType === "DAILY_BRIEF"
                      ? "🇰🇷 최근 국장 브리핑"
                      : latestBrief.reportType === "WEEKLY"
                        ? "☕ 최근 주말 전략 편지"
                        : "💬 최근 코치 브리핑"}
                </span>
                <p className="mt-0.5 line-clamp-2 text-[13px] leading-snug text-zinc-100 sm:truncate sm:text-sm">
                  {latestBrief.headline}
                </p>
              </div>
              <div className="flex shrink-0 items-center gap-2">
                <span className="text-sm text-emerald-300 md:hidden">›</span>
                <div className="hidden items-center gap-2 md:flex" onClick={(e) => e.stopPropagation()}>
                  {onOpenBriefings ? (
                    <button
                      type="button"
                      onClick={onOpenBriefings}
                      className="rounded-md border border-white/10 px-2.5 py-1.5 text-zinc-200 hover:bg-white/[0.06]"
                    >
                      브리핑 보기
                    </button>
                  ) : null}
                  {onAskCoach ? (
                    <button
                      type="button"
                      onClick={() => onAskCoach()}
                      className="rounded-md border border-emerald-300/40 bg-emerald-300 px-3 py-1.5 font-semibold text-surface-950 hover:bg-emerald-200"
                    >
                      코치 열기
                    </button>
                  ) : null}
                </div>
              </div>
            </div>
          ) : null}

          {/* Non-Held US/KR Market Radar & Watchlist */}
          <Suspense fallback={<TabPanelSkeleton />}>
            <WatchlistRadarPanel
              showDecimals={showDecimals}
              onSelectInstrument={setInsightInstrumentId}
              onCreateAlert={onCreateAlert}
              onAskCoach={onAskCoach}
            />
          </Suspense>
        </>
      ) : (
        <>
          {/* Mobile-First Hero Net Worth Card (< lg) — Immediate Above-the-Fold Visibility */}
          <section className="relative overflow-hidden rounded-2xl border border-white/[0.12] bg-gradient-to-br from-surface-900 via-surface-900 to-surface-950 p-4 shadow-[0_16px_48px_-20px_rgba(0,0,0,0.8)] lg:hidden">
            <div
              aria-hidden="true"
              className="pointer-events-none absolute -right-12 -top-12 h-36 w-36 rounded-full bg-emerald-400/[0.08] blur-2xl"
            />
            <div className="relative flex flex-wrap items-center justify-between gap-2 whitespace-nowrap">
              <div className="flex items-center gap-1">
                <span className="text-xs font-medium text-zinc-400">추정 순자산</span>
                <button
                  type="button"
                  onClick={toggleHidden}
                  aria-label={hidden ? "금액 보기" : "금액 숨기기"}
                  className="flex h-7 w-7 items-center justify-center rounded-lg text-zinc-400 transition active:scale-95 hover:bg-white/[0.06] hover:text-zinc-100"
                >
                  <EyeIcon hidden={hidden} className="h-4 w-4" />
                </button>
                <button
                  type="button"
                  onClick={toggleDecimals}
                  aria-pressed={showDecimals}
                  title={showDecimals ? "소수점 숨기기 (정수 표시)" : "소수점까지 자세히 보기"}
                  className={cn(
                    "rounded-md border px-1.5 py-0.5 font-mono text-xs font-medium transition active:scale-95",
                    showDecimals
                      ? "border-emerald-300/40 bg-emerald-300/15 text-emerald-200"
                      : "border-white/10 text-zinc-400 hover:text-zinc-200",
                  )}
                >
                  .00
                </button>
              </div>
              <div className="flex items-center gap-1.5">
                <button
                  type="button"
                  onClick={canSyncMarket ? handleRefreshMarketData : () => void reload()}
                  disabled={syncing || loading}
                  className="inline-flex h-8 items-center gap-1 rounded-lg border border-emerald-300/25 bg-emerald-300/10 px-2.5 text-xs font-medium text-emerald-100 transition active:scale-95 disabled:opacity-50"
                >
                  <RefreshIcon spinning={syncing || loading} className="h-3.5 w-3.5" />
                  <span>{syncing ? "갱신 중" : canSyncMarket ? "시세 갱신" : "새로고침"}</span>
                </button>
                <button
                  type="button"
                  onClick={onRecord}
                  className="inline-flex h-8 items-center rounded-lg border border-white/10 bg-white/[0.06] px-2.5 text-xs font-medium text-zinc-100 transition active:scale-95"
                >
                  + 기록
                </button>
              </div>
            </div>

            <p className="relative mt-2 font-mono text-3xl font-semibold tracking-tight tabular-nums text-zinc-50">
              {money(summary.netWorth)}
            </p>

            <div className="relative mt-3 flex flex-wrap gap-2 text-xs">
              <span className="inline-flex items-center gap-1.5 rounded-lg border border-white/[0.07] bg-white/[0.03] px-2.5 py-1.5">
                <span className="text-zinc-400">{earnedIn(periodLabel)} 번 돈{totalMarket}</span>
                <span className={cn("font-mono font-medium tabular-nums", profitClassName(periodGain))}>
                  {periodGain == null ? "대기" : changeMoney(periodGain)}
                </span>
                {attribution?.returnRate != null ? (
                  <span
                    className={cn("font-mono text-xs", profitClassName(attribution.returnRate))}
                  >
                    ({formatPercent(attribution.returnRate)})
                  </span>
                ) : null}
              </span>
              {outside.map(({ market, label, gain }) => (
                <span key={market} className="inline-flex flex-wrap items-center gap-x-1.5 rounded-lg border border-white/[0.07] bg-white/[0.03] px-2.5 py-1.5">
                  <span className="text-zinc-400">{label === "어젯밤" ? "어젯밤 미국 주식" : `${earnedIn(label)} 번 돈 (${market})`}</span>
                  <span className={cn("font-mono font-medium tabular-nums", profitClassName(gain))}>{changeMoney(gain)}</span>
                  {label === "어젯밤" ? <span className="text-zinc-500">(어제 번 돈에 포함)</span> : null}
                </span>
              ))}
              {attribution?.sessionNotice ? <span className="px-1 py-1.5 text-zinc-500">{attribution.sessionNotice}</span> : null}
              <span className="inline-flex items-center gap-1.5 rounded-lg border border-white/[0.07] bg-white/[0.03] px-2.5 py-1.5">
                <span className="text-zinc-400">누적 평가손익</span>
                <span className={cn("font-mono font-medium tabular-nums", profitClassName(performance.unrealizedProfit))}>
                  {changeMoney(performance.unrealizedProfit)}
                </span>
              </span>
              {performance.realizedProfit !== 0 ? (
                <span className="inline-flex items-center gap-1.5 rounded-lg border border-white/[0.07] bg-white/[0.03] px-2.5 py-1.5">
                  <span className="text-zinc-400">판 수익</span>
                  <span className={cn("font-mono font-medium tabular-nums", profitClassName(performance.realizedProfit))}>
                    {changeMoney(performance.realizedProfit)}
                  </span>
                </span>
              ) : null}
            </div>

            <div className="relative mt-3.5 flex flex-wrap items-center justify-between gap-2 border-t border-white/[0.07] pt-3 text-xs text-zinc-400">
              <div className="flex flex-wrap items-center gap-x-3 gap-y-1 font-mono tabular-nums">
                <span>총자산 {money(summary.totalAssets)}</span>
                {summary.totalLiabilities > 0 ? <span>부채 {money(summary.totalLiabilities)}</span> : null}
              </div>
              <button
                type="button"
                onClick={() => setShowFreshnessDetail((v) => !v)}
                className="inline-flex items-center gap-1 text-zinc-400 hover:text-zinc-200"
              >
                <span className={cn("h-1.5 w-1.5 rounded-full", data.freshness.staleHoldings > 0 ? "bg-amber-400" : "bg-emerald-400")} />
                <span>{collectedTime(data.freshness.latestCollectedAt)}</span>
                <span className="text-zinc-500">{showFreshnessDetail ? "▲" : "▼"}</span>
              </button>
            </div>

            {showFreshnessDetail ? (
              <div className="relative mt-2.5 grid gap-1 rounded-xl border border-white/[0.07] bg-black/30 p-3 text-xs leading-relaxed text-zinc-400">
                <p>
                  화면 갱신 {collectedTime(data.calculatedAt)} · 표시 중 1분마다 자동 갱신
                  {data.freshness.staleHoldings > 0 ? (
                    <span className="ml-1.5 text-amber-300">시세 확인 필요 {data.freshness.staleHoldings}건</span>
                  ) : null}
                </p>
                <p>
                  {data.integrations.kis.configured
                    ? data.integrations.kis.lastResult ?? "시세 API 키 설정됨 · 첫 수집 대기 중"
                    : "시세 API 키 미설정 (수동 시세 입력 사용 중)"}
                </p>
                {data.freshness.fxRates.length > 0 ? (
                  <p>적용 환율: {data.freshness.fxRates.map((fx) => `${fx.currency} ${formatNumber(fx.rateToKrw)}원 (${fx.rateDate})`).join(" · ")}</p>
                ) : null}
                <p className="text-zinc-500">시세는 정규장 중 5분마다, 환율은 10분마다 갱신해 증권사 실시간과 소폭 차이가 날 수 있습니다.</p>
              </div>
            ) : null}
          </section>

          <CashBalances cash={data.cash ?? []} hidden={hidden} />

          {/* Desktop Top Controls & Compact Collapsible Freshness Strip (>= lg) */}
          <div className="hidden gap-3 lg:grid">
            <div className="flex flex-wrap items-center justify-between gap-3 text-xs text-zinc-500">
              <div className="flex flex-wrap items-center gap-2">
                <span className={cn("h-1.5 w-1.5 rounded-full", data.freshness.staleHoldings > 0 ? "bg-amber-400" : "bg-emerald-400")} />
                <span>
                  시세 저장 {collectedTime(data.freshness.latestCollectedAt)}
                  {data.freshness.fxRates.length > 0
                    ? ` · ${data.freshness.fxRates.map((fx) => `${fx.currency} ${formatNumber(fx.rateToKrw)}원`).join(" · ")}`
                    : ""}
                </span>
                {data.freshness.staleHoldings > 0 ? (
                  <span className="text-amber-300">· 시세 확인 필요 {data.freshness.staleHoldings}건</span>
                ) : null}
                <button
                  type="button"
                  onClick={() => setShowFreshnessDetail((v) => !v)}
                  className="rounded border border-white/10 px-1.5 py-0.5 text-xs text-zinc-400 hover:bg-white/[0.05] hover:text-zinc-200"
                >
                  {showFreshnessDetail ? "안내 접기" : "수집 안내"}
                </button>
              </div>
              <div className="flex flex-wrap gap-2">
                {canSyncMarket ? (
                  <button
                    type="button"
                    disabled={syncing}
                    className="rounded-md border border-emerald-300/30 bg-emerald-300/10 px-2.5 py-1 text-emerald-100 hover:bg-emerald-300/20 disabled:cursor-not-allowed disabled:opacity-50"
                    onClick={handleRefreshMarketData}
                  >
                    {syncing ? "시세 갱신 중…" : "시세 갱신"}
                  </button>
                ) : null}
                <button type="button" className="rounded-md border border-white/10 px-2.5 py-1 text-zinc-300 hover:bg-white/[0.06] disabled:opacity-50" disabled={loading} onClick={() => void reload()}>
                  {loading ? "갱신 중…" : "새로고침"}
                </button>
                <button type="button" className="rounded-md border border-white/10 px-2.5 py-1 text-zinc-300 hover:bg-white/[0.06]" onClick={toggleHidden}>
                  {hidden ? "금액 보기" : "금액 숨기기"}
                </button>
                <button
                  type="button"
                  aria-pressed={showDecimals}
                  className={cn(
                    "rounded-md border px-2.5 py-1 transition",
                    showDecimals
                      ? "border-emerald-300/40 bg-emerald-300/15 text-emerald-100"
                      : "border-white/10 text-zinc-300 hover:bg-white/[0.06]",
                  )}
                  onClick={toggleDecimals}
                >
                  {showDecimals ? "소수점 숨기기" : "소수점 보기"}
                </button>
                <button type="button" className="rounded-md bg-emerald-300/10 px-2.5 py-1 text-emerald-200 hover:bg-emerald-300/20" onClick={onRecord}>
                  매매·입출금 기록
                </button>
              </div>
            </div>

            {showFreshnessDetail ? (
              <div className="rounded-md border border-white/10 px-4 py-3 text-xs leading-6 text-zinc-400">
                <p>국내·미국 주식은 정규장 중 5분마다 수집합니다. 화면 갱신 {collectedTime(data.calculatedAt)} · 표시 중 1분마다 갱신.</p>
                <p>
                  {data.integrations.kis.configured
                    ? data.integrations.kis.lastResult ?? "시세 API 키 설정됨 · 첫 수집 대기 중"
                    : "시세 API 키가 없어 자동 수집이 꺼져 있습니다. 설정 탭의 시세·환율에서 수동 입력할 수 있습니다."}
                  {data.integrations.kis.configured && data.integrations.kis.lastRunAt ? ` · ${collectedTime(data.integrations.kis.lastRunAt)}` : ""}
                </p>
                <p>수집 시각은 거래소 체결 시각과 다릅니다. 해외 시세 제공 지연과 10분마다 갱신하는 환율로 평가금액에 차이가 있을 수 있습니다.</p>
              </div>
            ) : null}

            <div className="grid grid-cols-4 gap-3">
              <MetricCard label="현재 추정 순자산" value={money(summary.netWorth)} detail="총자산에서 부채를 뺀 금액" />
              <MetricCard label="총자산" value={money(summary.totalAssets)} detail={`부채 ${money(summary.totalLiabilities)}`} />
              <MetricCard
                label={`${earnedIn(periodLabel)} 투자로 번 돈${totalMarket}`}
                value={changeMoney(periodGain)}
                detail={[
                  attribution
                    ? attribution.clampedToTrackingStart
                      ? `기록 시작 ${attribution.baseDate.slice(5)}~`
                      : `${attribution.baseDate} 대비`
                    : "이전 날짜 기록이 쌓이면 표시",
                  ...outside.map(({ market, label, gain }) =>
                    label === "어젯밤"
                      ? `어젯밤 미국 주식 ${changeMoney(gain)} (어제 번 돈에 포함)`
                      : `${earnedIn(label)} 번 돈 (${market}) ${changeMoney(gain)}`,
                  ),
                  ...(attribution?.sessionNotice ? [attribution.sessionNotice] : []),
                ].join(" · ")}
                valueClassName={profitClassName(periodGain)}
              />
              <MetricCard
                label="매입 평단 대비 누적 평가손익"
                value={changeMoney(performance.unrealizedProfit)}
                detail={`${performance.realizedProfit !== 0 ? `판 수익 ${changeMoney(performance.realizedProfit)} · ` : ""}누적 원금 ${money(performance.netContribution)}`}
                valueClassName={profitClassName(performance.unrealizedProfit)}
              />
            </div>
          </div>

          {empty ? (
            <Panel title="시작하기" description="세 단계면 대시보드가 채워집니다.">
              <ol className="grid gap-2 text-sm text-zinc-300">
                <li>1. 설정 탭의 계좌 관리에서 보유 계좌(증권·ISA·연금·예적금·보험·대출)를 추가합니다.</li>
                <li>2. 종목 마스터에서 보유 ETF·주식을 등록합니다.</li>
                <li>3. 거래 탭에서 오늘 기준 보유 수량과 현금 잔액을 등록하세요.</li>
              </ol>
              <button type="button" className="mt-4 text-sm font-semibold text-emerald-200 hover:underline" onClick={onStart}>
                계좌 추가하러 가기 →
              </button>
            </Panel>
          ) : null}

          {!empty ? (
            <AttributionPanel
              attribution={attribution}
              currentLabel={periodLabel}
              period={period}
              onChangePeriod={setPeriod}
              hidden={hidden}
              showDecimals={showDecimals}
              onSelectInstrument={setInsightInstrumentId}
            />
          ) : null}

          <UpcomingEvents onSelectInstrument={setInsightInstrumentId} />

          {/* Allocation & Net Worth Trend Charts */}
          <div className="grid gap-4 sm:gap-6 lg:grid-cols-2">
            <Panel
              title="순자산 추이"
              description="실선 순자산 · 점선 총자산 · 세로축은 0부터가 아님"
              actions={<SegmentedControl options={RANGES.map((id) => ({ id, label: id }))} value={range} onChange={setRange} />}
            >
              <NetWorthChart points={data.history} hidden={hidden} />
            </Panel>
            <Panel
              title="비중"
              description={donutView === "group" ? "부채 차감 전 총자산 기준" : "보유 종목 기준 실제 노출 (국내 상장 해외 ETF 포함)"}
              actions={<SegmentedControl options={DONUT_VIEWS} value={donutView} onChange={setDonutView} />}
            >
              <AllocationDonut slices={slicesFor(data, donutView)} hidden={hidden} />
            </Panel>
          </div>

          {/* Holdings Panel — Mobile 2-Column Touch Cards + Desktop Table */}
          <Panel
            title="보유 종목"
            description="종목을 탭하면 60일 가격 추이·내 평단선·정량 지표·코치 조언을 바로 확인할 수 있습니다."
            actions={
              <div className="flex w-full flex-wrap items-center justify-between gap-2 sm:w-auto sm:justify-end">
                <div className="flex rounded-lg border border-white/10 p-0.5 text-xs">
                  <button
                    type="button"
                    aria-pressed={holdingMetricView === "cumulative"}
                    onClick={() => setHoldingMetricView("cumulative")}
                    className={cn(
                      "rounded-md px-2.5 py-1 transition",
                      holdingMetricView === "cumulative" ? "bg-white/10 font-medium text-zinc-50" : "text-zinc-400 hover:text-zinc-100",
                    )}
                  >
                    누적 손익
                  </button>
                  <button
                    type="button"
                    aria-pressed={holdingMetricView === "period"}
                    onClick={() => setHoldingMetricView("period")}
                    className={cn(
                      "rounded-md px-2.5 py-1 transition",
                      holdingMetricView === "period" ? "bg-white/10 font-medium text-emerald-100" : "text-zinc-400 hover:text-zinc-100",
                    )}
                  >
                    {periodLabel} 변동
                  </button>
                </div>
                {data.holdings.some((holding) => holding.tradingCurrency === "USD") ? (
                  <button
                    type="button"
                    onClick={toggleDollars}
                    aria-pressed={inDollars}
                    aria-label="미국 주식을 달러로 보기"
                    className={cn(
                      "rounded-lg border px-2.5 py-1 font-mono text-xs transition",
                      inDollars ? "border-emerald-300/40 bg-emerald-300/15 text-emerald-100" : "border-white/10 text-zinc-400 hover:text-zinc-100",
                    )}
                  >
                    $ / ₩
                  </button>
                ) : null}
                {holdingAccounts.length > 1 ? (
                  <div className="no-scrollbar flex max-w-full gap-1 overflow-x-auto">
                    <button
                      type="button"
                      onClick={() => setHoldingAccountFilter("ALL")}
                      className={cn(
                        "shrink-0 rounded-full border px-2.5 py-1 text-xs transition",
                        holdingAccountFilter === "ALL"
                          ? "border-emerald-300/40 bg-emerald-300/15 font-medium text-emerald-100"
                          : "border-white/10 text-zinc-400 hover:text-zinc-100",
                      )}
                    >
                      전체 ({data.holdings.length})
                    </button>
                    {holdingAccounts.map((acc) => (
                      <button
                        key={acc.id}
                        type="button"
                        onClick={() => setHoldingAccountFilter(acc.id)}
                        className={cn(
                          "shrink-0 rounded-full border px-2.5 py-1 text-xs transition",
                          holdingAccountFilter === acc.id
                            ? "border-emerald-300/40 bg-emerald-300/15 font-medium text-emerald-100"
                            : "border-white/10 text-zinc-400 hover:text-zinc-100",
                        )}
                      >
                        {acc.name}
                      </button>
                    ))}
                  </div>
                ) : null}
              </div>
            }
          >
            {filteredHoldings.length === 0 ? (
              <EmptyState>보유 종목이 없습니다.</EmptyState>
            ) : (
              <>
                {/* Mobile Holding Cards (< md) — Toss / Brokerage App Style */}
                <div className="grid gap-2.5 md:hidden">
                  {filteredHoldings.map((holding) => {
                    const showPeriod = holdingMetricView === "period";
                    const primary = shown(holding, showPeriod);
                    return (
                      <button
                        key={`${holding.accountId}-${holding.instrumentId}`}
                        type="button"
                        onClick={() => setInsightInstrumentId(holding.instrumentId)}
                        className="grid w-full gap-2 rounded-xl border border-white/[0.08] bg-white/[0.025] p-3.5 text-left transition active:scale-[0.99] active:bg-white/[0.05]"
                      >
                        <div className="flex items-start justify-between gap-3">
                          <div className="min-w-0">
                            <div className="flex items-center gap-1.5">
                              <span className="truncate text-sm font-semibold text-zinc-50">{holding.name}</span>
                              {holding.priceStale ? (
                                <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-amber-400" title="시세 확인 필요" />
                              ) : null}
                            </div>
                            <p className="mt-0.5 truncate text-xs text-zinc-400">
                              {holding.accountName} · <span title={decimalHintNumber(holding.quantity, showDecimals, "주")}>{formatNumber(holding.quantity, showDecimals)}주</span>
                            </p>
                          </div>
                          <div className="shrink-0 text-right font-mono tabular-nums">
                            <p className="text-sm font-semibold text-zinc-50">{primary.value}</p>
                            <p
                              className={cn("mt-0.5 text-xs font-medium", profitClassName(primary.profit))}
                            >
                              {primary.profitText} ({formatPercent(primary.rate)})
                            </p>
                          </div>
                        </div>

                        <div className="flex items-end justify-between gap-2 border-t border-white/[0.06] pt-2 text-xs text-zinc-400">
                          <span className="flex min-w-0 flex-wrap gap-x-3 gap-y-1 font-mono tabular-nums [&>span]:whitespace-nowrap">
                            {dayLines(holding, showPeriod).map((line) => (
                              <span key={line.label} className={profitClassName(line.change)}>
                                {line.label} {line.change == null ? null : changeMoney(line.change)}
                                {line.rate != null ? ` (${formatPercent(line.rate)})` : ""}
                              </span>
                            ))}
                            <span>비중 {formatPercent(holding.weightPercent).replace("+", "")}</span>
                            <span>
                              평단 <span title={decimalHintNumber(holding.avgPriceLocal, showDecimals)}>{formatNumber(holding.avgPriceLocal, showDecimals)}</span> →{" "}
                              <span title={decimalHintNumber(holding.closePrice, showDecimals)} className="text-zinc-200">{formatNumber(holding.closePrice, showDecimals)}</span>
                            </span>
                          </span>
                          <span className="shrink-0 text-zinc-500">차트 · 코치 ›</span>
                        </div>
                        {holding.fxEffect != null && !hidden ? <FxSplit holding={holding} /> : null}
                      </button>
                    );
                  })}
                </div>

                {/* Desktop Table (>= md) */}
                <div className="hidden overflow-x-auto md:block">
                  <table className="w-full min-w-[780px] text-left text-sm">
                    <thead className="text-xs text-zinc-500">
                      <tr className="border-b border-white/10">
                        <th className="py-2 pr-3 font-medium">종목</th>
                        <th className="py-2 pr-3 font-medium">계좌</th>
                        <th className="py-2 pr-3 text-right font-medium">수량</th>
                        <th className="py-2 pr-3 text-right font-medium">기준 평단 / 최근 가격</th>
                        <th className="py-2 pr-3 text-right font-medium">평가금액</th>
                        <th className="py-2 pr-3 text-right font-medium">
                          {holdingMetricView === "period" ? `${periodLabel} 변동` : "누적 평가손익"}
                        </th>
                        <th className="py-2 text-right font-medium">비중</th>
                      </tr>
                    </thead>
                    <tbody>
                      {filteredHoldings.map((holding) => {
                        const showPeriod = holdingMetricView === "period";
                        const primary = shown(holding, showPeriod);
                        return (
                          <tr key={`${holding.accountId}-${holding.instrumentId}`} className="border-b border-white/5">
                            <td className="py-2 pr-3 text-zinc-100">
                              <button
                                type="button"
                                onClick={() => setInsightInstrumentId(holding.instrumentId)}
                                className="text-left font-medium text-zinc-100 underline decoration-white/20 underline-offset-4 transition hover:text-cyan-200 hover:decoration-cyan-300"
                              >
                                {holding.name}
                              </button>
                              <span className="block font-mono text-xs text-zinc-500">
                                {holding.symbol}
                                {holding.priceStale ? (
                                  <span className="ml-1 text-amber-300">{holding.priceDate ? "수집 지연·오래된 시세" : "시세 없음 · 기준가 평가"}</span>
                                ) : null}
                              </span>
                              {holding.priceDate ? (
                                <span className="block text-xs text-zinc-500">
                                  {holding.priceSource === "MANUAL" ? "수동" : "자동"} · 시세 기록일 {holding.priceDate} · 저장 {collectedTime(holding.priceCollectedAt)}
                                </span>
                              ) : null}
                            </td>
                            <td className="py-2 pr-3 text-zinc-400">{holding.accountName}</td>
                            <td
                              title={decimalHintNumber(holding.quantity, showDecimals, "주")}
                              className="py-2 pr-3 text-right font-mono tabular-nums"
                            >
                              {formatNumber(holding.quantity, showDecimals)}
                            </td>
                            <td className="py-2 pr-3 text-right font-mono tabular-nums text-zinc-400">
                              <span title={decimalHintNumber(holding.avgPriceLocal, showDecimals)}>{formatNumber(holding.avgPriceLocal, showDecimals)}</span> /{" "}
                              <span title={decimalHintNumber(holding.closePrice, showDecimals)} className="text-zinc-100">{formatNumber(holding.closePrice, showDecimals)}</span>
                            </td>
                            <td className="py-2 pr-3 text-right font-mono tabular-nums text-zinc-100">{primary.value}</td>
                            <td className={cn("py-2 pr-3 text-right font-mono tabular-nums", profitClassName(primary.profit))}>
                              {primary.profitText}{" "}
                              <span className="text-xs">
                                ({formatPercent(primary.rate)})
                              </span>
                              {hidden
                                ? null
                                : dayLines(holding, showPeriod).map((line) => (
                                    <span key={line.label} className={cn("block text-xs", profitClassName(line.change))}>
                                      {line.label} {line.change == null ? null : changeMoney(line.change)}
                                      {line.rate != null ? ` (${formatPercent(line.rate)})` : ""}
                                    </span>
                                  ))}
                              {holding.fxEffect != null && !hidden ? <FxSplit holding={holding} /> : null}
                            </td>
                            <td
                              className="py-2 text-right font-mono tabular-nums text-zinc-400"
                            >
                              {formatPercent(holding.weightPercent).replace("+", "")}
                            </td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </div>
              </>
            )}
          </Panel>

          {data.soldStocks?.length ? (
            <details className="rounded-xl border border-white/10 p-4 text-sm">
              <summary className="cursor-pointer font-medium text-zinc-300">
                판 종목 {data.soldStocks.length}개{" "}
                <span className={cn("font-mono tabular-nums", profitClassName(performance.realizedProfit))}>{changeMoney(performance.realizedProfit)}</span>
              </summary>
              <ul className="mt-3 divide-y divide-white/5">
                {data.soldStocks.map((stock) => (
                  <li key={stock.instrumentId}>
                    <button
                      type="button"
                      onClick={() => setInsightInstrumentId(stock.instrumentId)}
                      className="flex w-full items-center justify-between gap-3 py-2.5 text-left hover:bg-white/[0.03]"
                    >
                      <span className="min-w-0">
                        <span className="block truncate font-medium text-zinc-100">{stock.name}</span>
                        <span className="text-xs text-zinc-500">
                          {stock.lastSoldOn} · {stock.quantity > 0 ? `${formatNumber(stock.quantity, showDecimals)}주 남음` : "전량 매도"}
                        </span>
                      </span>
                      <span className="shrink-0 text-right font-mono tabular-nums">
                        <span className={cn("block font-medium", profitClassName(stock.realizedProfit))}>{changeMoney(stock.realizedProfit)}</span>
                        {stock.dividends > 0 ? <span className="text-xs text-zinc-500">배당 {money(stock.dividends)}</span> : null}
                      </span>
                    </button>
                  </li>
                ))}
              </ul>
            </details>
          ) : null}

          {!empty ? (
            <Suspense fallback={<TabPanelSkeleton />}>
              <CashflowIsaPanel
                hidden={hidden}
                onRecordDividend={onRecord}
                onSelectInstrument={setInsightInstrumentId}
              />
            </Suspense>
          ) : null}

          <details className="rounded-xl border border-white/10 p-4 text-sm">
            <summary className="cursor-pointer font-medium text-zinc-300">수익률과 누적 손익 자세히 보기</summary>
            <div className="mt-4 grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
              <MetricCard
                label={performance.xirrAnnualized === false ? "XIRR 기간 수익률" : "XIRR 연 수익률"}
                value={formatPercent(performance.xirr)}
                detail={`투자금 유입 시점 반영 · ${performance.since ?? "기록 없음"}부터`}
              />
              <MetricCard label="TWR (추적 시작 후 수익률)" value={formatPercent(performance.twr)} detail="기록 시점 사이의 순수 운용 수익률" />
              <MetricCard label="실현손익" value={money(performance.realizedProfit)} detail={`평가손익 ${money(performance.unrealizedProfit)}`} />
              <MetricCard label="분배금·배당" value={money(performance.dividendIncome)} detail={`누적 투자금 ${money(performance.netContribution)}`} />
            </div>
            <p className="mt-3 text-xs text-zinc-500">기초잔고의 기준가를 바탕으로 계산합니다. 과거 매입 평단을 넣었다면 등록 전 손익도 포함되므로 증권사 기간 수익률과 다를 수 있습니다.</p>
          </details>

          {data.upcomingMaturities.length > 0 ? (
            <Panel title="90일 내 만기">
              <ul className="grid gap-2 text-sm">
                {data.upcomingMaturities.map((maturity) => (
                  <li key={maturity.accountId} className="flex flex-wrap justify-between gap-2 rounded-md border border-white/10 px-4 py-3">
                    <span className="text-zinc-100">
                      {maturity.name} <span className="text-xs text-zinc-500">{accountTypeLabels[maturity.accountType]}</span>
                    </span>
                    <span className="text-zinc-400">
                      {maturity.maturityDate} (D-{maturity.daysLeft})
                      {maturity.expectedInterestAfterTax != null ? ` · 예상 세후 이자 ${money(maturity.expectedInterestAfterTax)}` : ""}
                    </span>
                  </li>
                ))}
              </ul>
            </Panel>
          ) : null}
        </>
      )}

      {insightInstrumentId != null ? (
        <Suspense fallback={null}>
          <InstrumentInsightModal
            accounts={data.accounts}
            instrumentId={insightInstrumentId}
            showDecimals={showDecimals}
            onClose={() => setInsightInstrumentId(null)}
            onCreateAlert={(id) => onCreateAlert?.(id)}
            onAskCoach={onAskCoach}
          />
        </Suspense>
      ) : null}
    </div>
  );
}
