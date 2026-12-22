import { useCallback, useEffect, useMemo, useState } from "react";
import { usePortfolioErrorHandler, usePortfolioResource } from "../../hooks/usePortfolioResource";
import {
  portfolioApi,
  type AiReportCategory,
  type AiReportDetail,
  type AiReportSummary,
  type BriefingSide,
  type OpinionResult,
  type ReportSource,
  type ReportType,
} from "../../services/portfolioApi";
import { cn } from "../../utils/cn";
import { ActionButton, EmptyState, FormMessage, Panel } from "./fields";
import { formatPercent, todayInSeoul } from "./labels";

const PAGE_SIZE = 10;
const loadIntegrations = () => portfolioApi.getIntegrations();

type DatePreset = "ALL" | "7D" | "THIS_MONTH" | "LAST_MONTH" | "CUSTOM";

const marketFilterTabs: { id: AiReportCategory; label: string }[] = [
  { id: "ALL", label: "전체" },
  { id: "US", label: "🇺🇸 미장" },
  { id: "KR", label: "🇰🇷 국장" },
  { id: "WEEKLY", label: "☕ 주간" },
];

const datePresetTabs: { id: DatePreset; label: string }[] = [
  { id: "ALL", label: "전체 기간" },
  { id: "7D", label: "최근 7일" },
  { id: "THIS_MONTH", label: "이번 달" },
  { id: "LAST_MONTH", label: "지난 달" },
  { id: "CUSTOM", label: "직접 선택" },
];

const reportTypeLabels: Record<ReportType, string> = {
  MORNING_BRIEF: "🇺🇸 미장 브리핑",
  DAILY_BRIEF: "🇰🇷 국장 브리핑",
  WEEKLY: "☕ 주말 전략 편지",
  ON_DEMAND: "🧑‍💼 종합 코칭",
};

const generateMeta: Record<ReportType, { title: string; summary: string; successNotice: string }> = {
  MORNING_BRIEF: {
    title: "🇺🇸 미장 브리핑을 생성하시겠습니까?",
    summary: "간밤 미국 4대 ETF 시세, WSJ·한경 글로벌 핵심 헤드라인, 내 보유 종목 개장 전 포인트를 한국어로 정리합니다.",
    successNotice: "🇺🇸 미장 브리핑(WSJ · 한경 글로벌 · 미국 ETF 4종) 생성을 시작했습니다.",
  },
  DAILY_BRIEF: {
    title: "🇰🇷 국장 브리핑을 생성하시겠습니까?",
    summary: "오늘 한경 증권·경제 핵심 이슈와 내 ISA·DC 계좌 마감 변동을 종합해 한국어로 코칭 브리핑을 작성합니다.",
    successNotice: "🇰🇷 국장 브리핑(한경 증권·경제 · 내 계좌 마감 진단) 생성을 시작했습니다.",
  },
  WEEKLY: {
    title: "☕ 주말 전략 편지를 생성하시겠습니까?",
    summary: "이번 주 한·미 시장 흐름과 주간 계좌·종목 기여도를 바탕으로 다음 주 투자 전략을 정리합니다.",
    successNotice: "☕ 주말 전략 편지 생성을 시작했습니다.",
  },
  ON_DEMAND: {
    title: "🧑‍💼 종합 코칭 리포트를 생성하시겠습니까?",
    summary: "현재 포트폴리오 구성과 최근 시장 이슈를 바탕으로 종합 진단을 작성합니다.",
    successNotice: "🧑‍💼 종합 코칭 리포트 생성을 시작했습니다.",
  },
};

function matchesMarketFilter(type: ReportType, filter: AiReportCategory): boolean {
  if (filter === "ALL") return true;
  if (filter === "US") return type === "MORNING_BRIEF";
  if (filter === "KR") return type === "DAILY_BRIEF";
  return type === "WEEKLY" || type === "ON_DEMAND";
}

function shiftDate(isoDate: string, days: number): string {
  const [y, m, d] = isoDate.split("-").map(Number);
  const utc = new Date(Date.UTC(y, m - 1, d + days));
  return utc.toISOString().slice(0, 10);
}

function lastMonthRange(todayIso: string): { fromDate: string; toDate: string } {
  const [y, m] = todayIso.split("-").map(Number);
  const first = new Date(Date.UTC(y, m - 2, 1));
  const last = new Date(Date.UTC(y, m - 1, 0));
  return {
    fromDate: first.toISOString().slice(0, 10),
    toDate: last.toISOString().slice(0, 10),
  };
}

const BEARISH_HINT_WORDS = [
  "하락", "급락", "약세", "우려", "경고", "쇼크", "적자", "하향", "순매도", "관세", "제재", "둔화", "위기", "부진", "악재", "차익실현", "폭락",
];

function isBearishRiskAlert(item: { severity: string; sentiment?: string | null; title: string; detail: string }): boolean {
  if (item.sentiment) {
    const upper = item.sentiment.toUpperCase();
    if (upper.includes("BEAR") || upper.includes("악재") || upper.includes("NEGATIVE") || upper.includes("RISK")) return true;
    if (upper.includes("BULL") || upper.includes("호재") || upper.includes("POSITIVE")) return false;
  }
  if (item.severity?.toUpperCase() === "HIGH") return true;
  const text = `${item.title} ${item.detail}`;
  return BEARISH_HINT_WORDS.some((w) => text.includes(w));
}

function stanceStyle(stance: string) {
  if (stance.includes("주의")) return "border-amber-300/30 bg-amber-400/10 text-amber-200";
  if (stance.includes("양호") || stance.includes("긍정") || stance.includes("매수")) {
    return "border-emerald-300/30 bg-emerald-300/10 text-emerald-200";
  }
  return "border-cyan-300/30 bg-cyan-400/10 text-cyan-200";
}

type AiReportPanelProps = {
  onOpenCoach?: (prompt?: string) => void;
  initialReportId?: number;
};

const sourceTime = new Intl.DateTimeFormat("ko-KR", { timeZone: "Asia/Seoul", dateStyle: "short", timeStyle: "short" });

function SourceList({ sources }: { sources?: ReportSource[] | null }) {
  if (!sources?.length) return null;
  return (
    <ul className="mt-2 grid gap-1 text-[11px] text-zinc-400 [overflow-wrap:anywhere]">
      {sources.map((source) => (
        <li key={source.url ?? source.title}>
          근거 · {source.publisher} ·{" "}
          {source.url && /^https?:\/\//i.test(source.url)
            ? <a href={source.url} target="_blank" rel="noopener noreferrer" className="inline-block py-1 text-cyan-200 underline">{source.title}</a>
            : source.title}
        </li>
      ))}
    </ul>
  );
}

function OpinionResults({ results }: { results: OpinionResult[] }) {
  return (
    <div className="rounded-lg border border-white/10 bg-white/[0.03] p-3.5">
      <h4 className="text-xs font-semibold text-zinc-200">🔎 지난 의견은 맞았을까</h4>
      <ul className="mt-2 grid gap-1.5 text-xs text-zinc-300 sm:grid-cols-2">
        {results.map((result) => (
          <li key={`${result.positive}-${result.weeks}`}>
            <strong className="font-medium text-zinc-100">{result.positive ? "긍정" : "주의"} 의견 {result.weeks}주 뒤</strong>
            {" · "}{result.count}건 중 {result.matched}건 맞음 · 평균 {formatPercent(result.averageChangePct, true)}
            {result.count < 10 ? <span className="text-zinc-500"> (표본 적음)</span> : null}
          </li>
        ))}
      </ul>
      <p className="mt-2 text-[11px] text-zinc-500">최근 13주 의견 기준. 긍정은 오르면, 주의는 내리면 맞은 것으로 봅니다. 시장 전체 등락은 반영하지 않았습니다.</p>
    </div>
  );
}

function DirectionCard({ bullish, side }: { bullish: boolean; side: BriefingSide }) {
  const direction = bullish ? "호재" : "악재";
  return (
    <section className="min-w-0 rounded-lg border border-white/10 bg-white/[0.02] p-3 [overflow-wrap:anywhere]">
      <h4 className={cn("mb-3 font-semibold", bullish ? "text-rose-300" : "text-sky-300")}>{direction}</h4>
      {side.errorMessage ? (
        <div className="text-sm text-zinc-300">
          <p role="alert">{direction}를 생성하지 못했습니다. 잠시 후 브리핑을 다시 생성해 주세요.</p>
          <details className="mt-2 text-xs">
            <summary className="cursor-pointer">오류 상세 보기</summary>
            <p className="mt-2 max-h-40 overflow-y-auto">{side.errorMessage}</p>
          </details>
        </div>
      ) : side.items.length === 0 ? (
        <p className="text-sm text-zinc-400">확인된 {direction}가 없습니다.</p>
      ) : (
        <ul className="grid gap-3">
          {side.items.map((item) => (
            <li key={item.symbol + item.name} className="grid min-w-0 gap-2 rounded-md bg-surface-900/70 p-3 text-sm text-zinc-200">
              <div className="flex flex-wrap items-baseline justify-between gap-x-2">
                <h5 className="font-semibold text-zinc-50">{item.name} <span className="text-xs text-zinc-400">{item.symbol}</span></h5>
                <span className={cn("font-mono tabular-nums", bullish ? "text-rose-400" : "text-sky-400")}>
                  {formatPercent(item.changePct, true)}
                </span>
              </div>
              {item.comparisonPct != null && <p className="text-xs text-zinc-400">비교 · {item.comparisonName} {formatPercent(item.comparisonPct, true)}</p>}
              {item.event && <p><strong>확인된 사건</strong> · {item.event}</p>}
              <p><strong>{item.event ? "가능한 영향" : "관측된 흐름"}</strong> · {item.explanation}</p>
              {item.watchPoint && <p className="text-xs text-zinc-400">확인할 조건 · {item.watchPoint}</p>}
              <p className="text-xs text-zinc-400">시세 · {item.priceSource}</p>
              {item.sources.map((source) => (
                <p key={source.url ?? source.title} className="text-xs text-zinc-400">
                  {source.publisher} · {sourceTime.format(new Date(source.publishedAt))} KST ·{" "}
                  {source.url && /^https?:\/\//i.test(source.url)
                    ? <a href={source.url} target="_blank" rel="noopener noreferrer" className="text-cyan-200 underline">{source.title}</a>
                    : source.title}
                </p>
              ))}
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

export function AiReportPanel({ onOpenCoach, initialReportId }: AiReportPanelProps) {
  const { data: integrations } = usePortfolioResource(loadIntegrations);
  const handleError = usePortfolioErrorHandler();

  const [marketFilter, setMarketFilter] = useState<AiReportCategory>("ALL");
  const [datePreset, setDatePreset] = useState<DatePreset>("ALL");
  const [customFromDate, setCustomFromDate] = useState("");
  const [customToDate, setCustomToDate] = useState("");

  const [reports, setReports] = useState<AiReportSummary[]>([]);
  const [currentPage, setCurrentPage] = useState(0);
  const [totalElements, setTotalElements] = useState(0);
  const [hasNext, setHasNext] = useState(false);
  const [categoryCounts, setCategoryCounts] = useState<Record<AiReportCategory, number>>({
    ALL: 0,
    US: 0,
    KR: 0,
    WEEKLY: 0,
  });
  const [loadingList, setLoadingList] = useState(false);
  const [loadingMore, setLoadingMore] = useState(false);
  const [listError, setListError] = useState<string | null>(null);

  const [selectedId, setSelectedId] = useState<number | null>(initialReportId ?? null);
  const [detail, setDetail] = useState<AiReportDetail | null>(null);
  const [notifyDiscord, setNotifyDiscord] = useState(true);
  const [pendingGenerateType, setPendingGenerateType] = useState<ReportType | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [message, setMessage] = useState<{ error?: string; success?: string }>({});

  const geminiConfigured = !!integrations?.gemini?.configured;
  const discordConfigured = !!integrations?.discord?.configured;
  const tossConfigured = !!integrations?.toss?.configured;

  const { fromDate, toDate, invalidCustomRange } = useMemo(() => {
    const today = todayInSeoul();
    if (datePreset === "ALL") {
      return { fromDate: undefined, toDate: undefined, invalidCustomRange: false };
    }
    if (datePreset === "7D") {
      return { fromDate: shiftDate(today, -6), toDate: today, invalidCustomRange: false };
    }
    if (datePreset === "THIS_MONTH") {
      return { fromDate: `${today.slice(0, 7)}-01`, toDate: today, invalidCustomRange: false };
    }
    if (datePreset === "LAST_MONTH") {
      return { ...lastMonthRange(today), invalidCustomRange: false };
    }
    const invalid = !!(customFromDate && customToDate && customFromDate > customToDate);
    return {
      fromDate: customFromDate || undefined,
      toDate: customToDate || undefined,
      invalidCustomRange: invalid,
    };
  }, [datePreset, customFromDate, customToDate]);

  const fetchPage = useCallback(
    async (page: number, append: boolean) => {
      if (invalidCustomRange) {
        setListError("시작일이 종료일보다 늦을 수 없습니다.");
        return;
      }
      setListError(null);
      if (append) {
        setLoadingMore(true);
      } else {
        setLoadingList(true);
      }
      try {
        const res = await portfolioApi.getAiReportsPage({
          category: marketFilter,
          fromDate,
          toDate,
          page,
          size: PAGE_SIZE,
        });
        setReports((prev) => {
          if (!append) return res.items;
          const seen = new Set(prev.map((item) => item.id));
          const merged = [...prev];
          for (const item of res.items) {
            if (!seen.has(item.id)) {
              merged.push(item);
            }
          }
          return merged;
        });
        setCurrentPage(res.page);
        setTotalElements(res.totalElements);
        setHasNext(res.hasNext);
        setCategoryCounts(res.categoryCounts);
      } catch (err) {
        setListError(handleError(err));
      } finally {
        setLoadingList(false);
        setLoadingMore(false);
      }
    },
    [marketFilter, fromDate, toDate, invalidCustomRange, handleError],
  );

  useEffect(() => {
    void fetchPage(0, false);
  }, [fetchPage]);

  const activeId =
    selectedId != null &&
    ((selectedId === initialReportId && marketFilter === "ALL" && datePreset === "ALL") ||
      reports.some((r) => r.id === selectedId) ||
      (detail?.id === selectedId && matchesMarketFilter(detail.reportType, marketFilter)))
      ? selectedId
      : (reports[0]?.id ?? null);

  useEffect(() => {
    if (activeId == null) {
      setDetail(null);
      return;
    }
    let cancelled = false;
    portfolioApi
      .getAiReport(activeId)
      .then((loaded) => {
        if (!cancelled) setDetail(loaded);
      })
      .catch((err) => {
        if (!cancelled) setMessage({ error: handleError(err) });
      });
    return () => {
      cancelled = true;
    };
  }, [activeId, handleError]);

  useEffect(() => {
    if (!detail || detail.status !== "GENERATING") return;
    const timer = window.setInterval(async () => {
      try {
        const updated = await portfolioApi.getAiReport(detail.id);
        setDetail(updated);
        if (updated.status !== "GENERATING") {
          await fetchPage(0, false);
        }
      } catch {
        // retry on next tick
      }
    }, 2000);
    return () => window.clearInterval(timer);
  }, [detail, fetchPage]);

  useEffect(() => {
    if (!pendingGenerateType) return;
    function onKeyDown(event: KeyboardEvent) {
      if (event.key === "Escape" && !submitting) {
        setPendingGenerateType(null);
      }
    }
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [pendingGenerateType, submitting]);

  async function handleConfirmGenerate() {
    if (!pendingGenerateType) return;
    const type = pendingGenerateType;
    setSubmitting(true);
    setMessage({});
    try {
      const created = await portfolioApi.generateAiReport(type, discordConfigured && notifyDiscord);
      setPendingGenerateType(null);
      const nextFilter =
        marketFilter !== "ALL" && !matchesMarketFilter(type, marketFilter)
          ? type === "MORNING_BRIEF"
            ? "US"
            : type === "DAILY_BRIEF"
              ? "KR"
              : "WEEKLY"
          : marketFilter;
      const resetDate = datePreset === "LAST_MONTH" || datePreset === "CUSTOM";
      const filterChanged = nextFilter !== marketFilter || resetDate;
      if (nextFilter !== marketFilter) {
        setMarketFilter(nextFilter);
      }
      if (resetDate) {
        setDatePreset("ALL");
      }
      setSelectedId(created.id);
      setDetail(created);
      if (!filterChanged) {
        await fetchPage(0, false);
      }
      setMessage({ success: generateMeta[type].successNotice });
    } catch (err) {
      setPendingGenerateType(null);
      setMessage({ error: handleError(err) });
    } finally {
      setSubmitting(false);
    }
  }

  async function handleDelete(id: number) {
    if (!window.confirm("이 브리핑을 삭제할까요?")) return;
    try {
      await portfolioApi.deleteAiReport(id);
      if (selectedId === id) {
        setSelectedId(null);
        setDetail(null);
      }
      await fetchPage(0, false);
    } catch (err) {
      setMessage({ error: handleError(err) });
    }
  }

  const generating = submitting || detail?.status === "GENERATING";
  const remainingCount = Math.max(0, totalElements - reports.length);

  return (
    <div className="grid gap-6">
      <Panel
        title="국장 · 미장 브리핑 보관함"
        description="평일 07:45 🇺🇸 미장 브리핑(WSJ·한경 글로벌·미국 ETF), 평일 16:05 🇰🇷 국장 브리핑(한경 증권·경제·계좌 마감), 토요일 10:00 ☕ 주말 편지가 자동 저장·Discord 발송됩니다."
        actions={
          <div className="grid w-full gap-2 sm:flex sm:w-auto sm:flex-wrap sm:items-center">
            {discordConfigured ? (
              <label className="flex items-center gap-1.5 text-xs text-zinc-300 sm:mr-1">
                <input
                  type="checkbox"
                  checked={notifyDiscord}
                  onChange={(e) => setNotifyDiscord(e.target.checked)}
                  className="rounded border-white/20 bg-surface-900"
                />
                Discord 전송
              </label>
            ) : null}
            <div className="grid grid-cols-2 gap-2 sm:flex">
              <ActionButton
                disabled={!geminiConfigured || generating}
                onClick={() => setPendingGenerateType("MORNING_BRIEF")}
                title="간밤 미국 4대 ETF + WSJ Markets/Business + 한경 글로벌 + 내 보유 종목 개장 전 포인트"
              >
                🇺🇸 미장 브리핑
              </ActionButton>
              <ActionButton
                variant="primary"
                disabled={!geminiConfigured || generating}
                onClick={() => setPendingGenerateType("DAILY_BRIEF")}
                title="오늘 한경 증권·경제 핵심 이슈 + 내 ISA/DC 계좌 마감 진단"
              >
                {generating ? "생성 중…" : "🇰🇷 국장 브리핑"}
              </ActionButton>
            </div>
          </div>
        }
      >
        <div className="grid gap-4">
          {/* US / KR / Weekly Market Filter Tabs with Server-Side Totals */}
          <div className="grid gap-2.5">
            <div className="grid grid-cols-4 gap-1 rounded-xl border border-white/10 bg-white/[0.02] p-1 sm:inline-flex sm:w-fit">
              {marketFilterTabs.map((tab) => {
                const count = categoryCounts[tab.id] ?? 0;
                const active = marketFilter === tab.id;
                return (
                  <button
                    key={tab.id}
                    type="button"
                    onClick={() => setMarketFilter(tab.id)}
                    className={cn(
                      "min-h-9 rounded-lg px-2.5 py-1.5 text-xs font-medium transition sm:px-3.5",
                      active ? "bg-white/10 text-emerald-100 shadow-sm" : "text-zinc-400 hover:bg-white/[0.04] hover:text-zinc-100",
                    )}
                  >
                    <span>{tab.label}</span>
                    {count > 0 ? <span className="ml-1 font-mono text-[10px] opacity-70">{count}</span> : null}
                  </button>
                );
              })}
            </div>

            {/* Date Filter Presets + Optional Custom Range */}
            <div className="flex flex-wrap items-center gap-1.5">
              {datePresetTabs.map((preset) => {
                const active = datePreset === preset.id;
                return (
                  <button
                    key={preset.id}
                    type="button"
                    onClick={() => setDatePreset(preset.id)}
                    className={cn(
                      "rounded-lg border px-2.5 py-1 text-xs transition",
                      active
                        ? "border-cyan-300/35 bg-cyan-300/10 font-medium text-cyan-100"
                        : "border-white/10 bg-white/[0.02] text-zinc-400 hover:border-white/20 hover:text-zinc-200",
                    )}
                  >
                    {preset.label}
                  </button>
                );
              })}

              {datePreset === "CUSTOM" ? (
                <div className="flex flex-wrap items-center gap-1.5 text-xs">
                  <input
                    type="date"
                    aria-label="브리핑 조회 시작일"
                    max={todayInSeoul()}
                    value={customFromDate}
                    onChange={(e) => setCustomFromDate(e.target.value)}
                    className="rounded-lg border border-white/15 bg-surface-900 px-2 py-1 text-xs text-zinc-100 focus:border-cyan-300/50 focus:outline-none"
                  />
                  <span className="text-zinc-500">~</span>
                  <input
                    type="date"
                    aria-label="브리핑 조회 종료일"
                    max={todayInSeoul()}
                    value={customToDate}
                    onChange={(e) => setCustomToDate(e.target.value)}
                    className="rounded-lg border border-white/15 bg-surface-900 px-2 py-1 text-xs text-zinc-100 focus:border-cyan-300/50 focus:outline-none"
                  />
                  {(customFromDate || customToDate) ? (
                    <button
                      type="button"
                      onClick={() => {
                        setCustomFromDate("");
                        setCustomToDate("");
                      }}
                      className="rounded-md px-2 py-1 text-[11px] text-zinc-400 hover:bg-white/[0.06] hover:text-zinc-200"
                    >
                      초기화
                    </button>
                  ) : null}
                </div>
              ) : null}
            </div>
          </div>

          <div className="flex flex-wrap gap-2 text-xs">
            <span className="rounded border border-cyan-300/25 bg-cyan-300/10 px-2.5 py-1 text-cyan-200">
              뉴스 소스: 월스트리트저널 · 한경 (100% 한국어)
            </span>
            <span className={cn("rounded border px-2.5 py-1", tossConfigured ? "border-emerald-300/30 bg-emerald-300/10 text-emerald-200" : "border-white/10 text-zinc-500")}>
              토스 60일 캔들: {tossConfigured ? "포함됨" : "미연결 (KIS 기준)"}
            </span>
            <span className={cn("rounded border px-2.5 py-1", discordConfigured ? "border-emerald-300/30 bg-emerald-300/10 text-emerald-200" : "border-white/10 text-zinc-500")}>
              Discord 푸시: {discordConfigured ? "연결됨" : "미연결"}
            </span>
          </div>

          <FormMessage error={message.error ?? listError} success={message.success} />

          {!loadingList && !detail && reports.length === 0 ? (
            <EmptyState>
              {geminiConfigured
                ? marketFilter === "ALL" && datePreset === "ALL"
                  ? "아직 저장된 브리핑이 없습니다. 상단에서 '🇺🇸 미장 브리핑' 또는 '🇰🇷 국장 브리핑'을 눌러보세요."
                  : "선택한 조건(분류·기간)에 해당하는 브리핑이 없습니다."
                : "GitHub Secrets에 GEMINI_API_KEY를 등록하면 미장·국장·주말 자동 코칭 브리핑이 켜집니다."}
            </EmptyState>
          ) : null}

          {detail ? (
            <div className="grid min-w-0 gap-5 rounded-lg border border-white/10 bg-white/[0.02] p-4 sm:p-5">
              <div className="flex flex-wrap items-start justify-between gap-3 border-b border-white/10 pb-3">
                <div>
                  <div className="flex flex-wrap items-center gap-2 text-xs text-zinc-400">
                    <span className="rounded bg-white/[0.06] px-2 py-0.5 text-zinc-200">{reportTypeLabels[detail.reportType]}</span>
                    <span>{detail.reportDate}</span>
                    <span className="font-mono text-zinc-500">({detail.modelName})</span>
                  </div>
                  <h3 className="mt-2 text-lg font-semibold text-zinc-50">
                    {detail.status === "GENERATING"
                      ? "코치가 브리핑을 작성하고 있습니다…"
                      : detail.status === "FAILED"
                        ? "브리핑 생성 실패"
                        : detail.headline}
                  </h3>
                </div>
                <div className="flex items-center gap-2">
                  {detail.status === "READY" && onOpenCoach ? (
                    <ActionButton
                      onClick={() =>
                        onOpenCoach(
                          `방금 받은 브리핑("${detail.headline ?? ""}") 내용을 쉬운 한국어로 더 풀어주고, 내가 이번 주에 가장 먼저 취해야 할 행동을 선택지 1안/2안으로 자세히 조언해 줘.`,
                        )
                      }
                    >
                      💬 코치에게 이어서 묻기
                    </ActionButton>
                  ) : null}
                  <ActionButton variant="danger" onClick={() => void handleDelete(detail.id)}>
                    삭제
                  </ActionButton>
                </div>
              </div>

              {detail.status === "GENERATING" ? (
                <p className="py-6 text-center text-sm text-zinc-400">
                  {detail.reportType === "MORNING_BRIEF"
                    ? "간밤 미국 4대 ETF 시세와 WSJ · 한경 글로벌 헤드라인을 정리하고 있습니다…"
                    : "오늘 한경 증권·경제 이슈와 내 계좌 마감 흐름을 분석해 코칭을 작성 중입니다…"}
                </p>
              ) : null}

              {detail.status === "FAILED" ? (
                <div className="min-w-0 rounded-md border border-rose-300/20 bg-rose-400/10 px-3 py-2 text-sm text-rose-200">
                  <p role="alert">잠시 후 브리핑을 다시 생성해 주세요.</p>
                  {detail.errorMessage ? (
                    <details className="mt-2">
                      <summary className="cursor-pointer text-xs">오류 상세 보기</summary>
                      <p className="mt-2 max-h-40 overflow-y-auto whitespace-pre-wrap font-mono text-xs [overflow-wrap:anywhere]">
                        {detail.errorMessage}
                      </p>
                    </details>
                  ) : null}
                </div>
              ) : null}

              {detail.status === "READY" && detail.content ? (
                <div className="grid gap-5">
                  <div className="grid gap-2 text-sm leading-relaxed text-zinc-200">
                    <p>{detail.content.overallSummary}</p>
                    {detail.content.marketContext ? (
                      <p className="rounded-md border border-white/10 bg-white/[0.03] px-3.5 py-2.5 text-xs text-zinc-300">
                        <span className="font-semibold text-zinc-100">
                          {detail.reportType === "MORNING_BRIEF" ? "🇺🇸·🇰🇷 시장 흐름: " : "시장·계좌 맥락: "}
                        </span>
                        {detail.content.marketContext}
                      </p>
                    ) : null}
                  </div>

                  {detail.content.directionalBriefings ? (
                    <div className="min-w-0 space-y-2">
                      <p className="text-xs text-zinc-400">
                        거래일 {detail.content.directionalBriefings.tradingDate}
                        {(detail.content.directionalBriefings.bullish.errorMessage || detail.content.directionalBriefings.bearish.errorMessage)
                          && " · 일부 생성 실패"}
                      </p>
                      <div className="grid min-w-0 gap-3 sm:grid-cols-2">
                        <DirectionCard bullish side={detail.content.directionalBriefings.bullish} />
                        <DirectionCard bullish={false} side={detail.content.directionalBriefings.bearish} />
                      </div>
                    </div>
                  ) : detail.content.riskAlerts.length > 0 ? (() => {
                    const bullish = detail.content.riskAlerts.filter((r) => !isBearishRiskAlert(r));
                    const bearish = detail.content.riskAlerts.filter((r) => isBearishRiskAlert(r));
                    return (
                      <div className="grid gap-3 sm:grid-cols-2">
                        <div className="grid content-start gap-2">
                          <h4 className="text-xs font-semibold text-emerald-200">
                            {detail.reportType === "MORNING_BRIEF" ? "📈 간밤 미국 호재 · 상승 동력" : "📈 오늘의 호재 · 상승 동력"}
                          </h4>
                          {bullish.length === 0 ? (
                            <p className="rounded-md border border-white/10 bg-white/[0.02] p-3 text-xs text-zinc-500">
                              뚜렷한 신규 호재 소식이 없습니다.
                            </p>
                          ) : (
                            bullish.map((item, idx) => (
                              <div key={`bull-${idx}`} className="rounded-md border border-emerald-300/25 bg-emerald-300/[0.06] p-3 text-xs text-emerald-100">
                                <p className="font-semibold">📈 {item.title}</p>
                                <p className="mt-1 text-zinc-200/90">{item.detail}</p>
                                <SourceList sources={item.sources} />
                              </div>
                            ))
                          )}
                        </div>

                        <div className="grid content-start gap-2">
                          <h4 className="text-xs font-semibold text-rose-200">
                            {detail.reportType === "MORNING_BRIEF" ? "🚨 간밤 미국 악재 · 경계 리스크" : "🚨 오늘의 악재 · 경계 리스크"}
                          </h4>
                          {bearish.length === 0 ? (
                            <p className="rounded-md border border-white/10 bg-white/[0.02] p-3 text-xs text-zinc-500">
                              뚜렷한 신규 악재·경고 소식이 없습니다.
                            </p>
                          ) : (
                            bearish.map((item, idx) => (
                              <div key={`bear-${idx}`} className="rounded-md border border-rose-300/30 bg-rose-400/10 p-3 text-xs text-rose-100">
                                <p className="font-semibold">🚨 {item.title}</p>
                                <p className="mt-1 text-rose-100/90">{item.detail}</p>
                                <SourceList sources={item.sources} />
                              </div>
                            ))
                          )}
                        </div>
                      </div>
                    );
                  })() : null}

                  {(detail.content.marketSpotlights?.length ?? 0) > 0 ? (
                    <div className="grid gap-2">
                      <h4 className="text-xs font-semibold uppercase tracking-wider text-zinc-400">
                        🔥 비보유 시장 주목주 (섹터·거래대금·뉴스 기반 호재 & 악재)
                      </h4>
                      <div className="grid gap-2.5 sm:grid-cols-2">
                        {detail.content.marketSpotlights!.map((spot, idx) => {
                          const isBear = !!spot.sentiment && spot.sentiment.toUpperCase().includes("BEAR");
                          return (
                            <div
                              key={`spot-${idx}`}
                              className={cn(
                                "rounded-lg border p-3.5 text-xs",
                                isBear
                                  ? "border-sky-300/25 bg-sky-400/[0.06]"
                                  : "border-rose-300/25 bg-rose-400/[0.06]",
                              )}
                            >
                              <div className="flex flex-wrap items-center justify-between gap-2">
                                <div className="min-w-0">
                                  <span className="font-semibold text-zinc-100">{spot.name}</span>{" "}
                                  <span className="font-mono text-[11px] text-zinc-400">{spot.symbol}</span>
                                  {spot.sector ? (
                                    <span className="ml-1.5 rounded bg-white/[0.06] px-1.5 py-0.5 text-[10px] text-zinc-300">
                                      {spot.sector}
                                    </span>
                                  ) : null}
                                </div>
                                <span
                                  className={cn(
                                    "rounded px-2 py-0.5 text-[11px] font-medium",
                                    isBear ? "bg-sky-400/15 text-sky-200" : "bg-rose-400/15 text-rose-200",
                                  )}
                                >
                                  {isBear ? "🚨 악재·주의" : "📈 호재·강세"}
                                  {spot.changeSummary ? ` · ${spot.changeSummary}` : ""}
                                </span>
                              </div>
                              <p className="mt-2 leading-relaxed text-zinc-200">{spot.whyHot}</p>
                              <SourceList sources={spot.sources} />
                              {spot.relationToMe ? (
                                <p className="mt-1.5 text-[11px] text-zinc-400">내 계좌 시각: {spot.relationToMe}</p>
                              ) : null}
                              {onOpenCoach ? (
                                <div className="mt-2 flex justify-end">
                                  <button
                                    type="button"
                                    onClick={() =>
                                      onOpenCoach(
                                        `브리핑 주목주로 나온 ${spot.name}(${spot.symbol})의 호재와 악재를 더 자세히 비교해 주고, 내 현재 포트폴리오에 관심 종목으로 추가하거나 편입할 가치가 있는지 알려줘.`,
                                      )
                                    }
                                    className="rounded bg-white/[0.07] px-2 py-0.5 text-[11px] text-emerald-200 hover:bg-emerald-300/20"
                                  >
                                    💬 코치에게 이 종목 묻기
                                  </button>
                                </div>
                              ) : null}
                            </div>
                          );
                        })}
                      </div>
                    </div>
                  ) : null}

                  {(detail.content.watchlistSignals?.length ?? 0) > 0 ? (
                    <div className="grid gap-2">
                      <h4 className="text-xs font-semibold uppercase tracking-wider text-amber-200/90">
                        👀 내 관심 종목 체크
                      </h4>
                      <div className="grid gap-2.5 sm:grid-cols-2">
                        {detail.content.watchlistSignals!.map((w, idx) => (
                          <div key={`watch-${idx}`} className="rounded-md border border-amber-300/20 bg-amber-300/[0.04] p-3.5 text-xs">
                            <div className="flex items-center justify-between gap-2">
                              <span className="font-medium text-zinc-100">
                                ⭐ {w.name} <span className="font-mono text-zinc-500">{w.symbol}</span>
                              </span>
                              <span className={cn("rounded border px-2 py-0.5 text-[11px] font-medium", stanceStyle(w.stance))}>
                                {w.stance}
                              </span>
                            </div>
                            <p className="mt-2 leading-relaxed text-zinc-200">{w.summary}</p>
                            {w.actionNote ? <p className="mt-1 text-amber-200/80">메모 비교: {w.actionNote}</p> : null}
                          </div>
                        ))}
                      </div>
                    </div>
                  ) : null}

                  {detail.content.ongoingContextSummary ? (
                    <div className="rounded-lg border border-white/10 bg-white/[0.03] p-3.5">
                      <h4 className="text-xs font-semibold text-zinc-200">📌 이미 알고 있는 기존 흐름 정리</h4>
                      <p className="mt-1.5 text-xs leading-relaxed text-zinc-300">{detail.content.ongoingContextSummary}</p>
                    </div>
                  ) : null}

                  {detail.content.holdingAnalyses.length > 0 ? (
                    <div className="grid gap-2">
                      <h4 className="text-xs font-semibold uppercase tracking-wider text-zinc-400">
                        {detail.reportType === "MORNING_BRIEF" ? "🎯 내 보유 종목 개장 전 포인트" : "👀 보유 종목별 코치 진단"}
                      </h4>
                      <div className="grid gap-2.5 sm:grid-cols-2">
                        {detail.content.holdingAnalyses.map((item, idx) => (
                          <div key={idx} className="rounded-md border border-white/10 bg-surface-900/60 p-3.5 text-sm">
                            <div className="flex items-center justify-between gap-2">
                              <span className="font-medium text-zinc-100">
                                {item.name} <span className="font-mono text-xs text-zinc-500">{item.symbol}</span>
                              </span>
                              <span className={cn("rounded border px-2 py-0.5 text-xs font-medium", stanceStyle(item.stance))}>
                                {item.stance}
                              </span>
                            </div>
                            <p className="mt-2 text-xs leading-relaxed text-zinc-300">{item.summary}</p>
                            {item.watchPoint ? <p className="mt-1.5 text-xs text-zinc-400">포인트: {item.watchPoint}</p> : null}
                          </div>
                        ))}
                      </div>
                    </div>
                  ) : null}

                  {detail.content.opinionResults?.length ? <OpinionResults results={detail.content.opinionResults} /> : null}

                  {detail.content.actionChecklist.length > 0 ? (
                    <div className="rounded-md border border-emerald-300/20 bg-emerald-300/[0.04] p-3.5">
                      <h4 className="text-xs font-semibold text-emerald-200">
                        {detail.reportType === "MORNING_BRIEF" ? "☕ 출근길 코치의 한마디" : "🧭 코치의 추천 액션"}
                      </h4>
                      <ul className="mt-2 grid gap-1.5 text-xs text-zinc-200">
                        {detail.content.actionChecklist.map((item, idx) => (
                          <li key={idx}>• {item}</li>
                        ))}
                      </ul>
                    </div>
                  ) : null}

                  {detail.content.finalEasySummary ? (
                    <div className="rounded-lg border border-cyan-300/25 bg-cyan-300/[0.06] p-3.5">
                      <h4 className="text-xs font-semibold text-cyan-200">📝 마지막 핵심 정리 (쉬운 3줄 요약)</h4>
                      <p className="mt-1.5 whitespace-pre-line text-xs leading-relaxed text-zinc-100">
                        {detail.content.finalEasySummary}
                      </p>
                    </div>
                  ) : null}

                  {detail.content.removedCount ? (
                    <p className="text-xs text-zinc-500">
                      근거나 수치가 원본 자료와 맞지 않는 내용 {detail.content.removedCount}곳을 뺐습니다.
                    </p>
                  ) : null}
                </div>
              ) : null}
            </div>
          ) : null}
        </div>
      </Panel>

      {reports.length > 0 ? (
        <Panel
          title={`이전 브리핑 목록 (${marketFilterTabs.find((t) => t.id === marketFilter)?.label})`}
          description={`총 ${totalElements}건 중 ${reports.length}건 표시${fromDate || toDate ? ` · 기간 ${fromDate ?? "처음"} ~ ${toDate ?? "오늘"}` : ""}`}
        >
          <div className="grid gap-3">
            <ul className="grid gap-2 text-sm">
              {reports.map((item) => (
                <li key={item.id}>
                  <button
                    type="button"
                    onClick={() => setSelectedId(item.id)}
                    className={cn(
                      "grid w-full gap-1.5 rounded-xl border px-3.5 py-3 text-left transition sm:flex sm:items-center sm:justify-between sm:gap-3",
                      item.id === activeId
                        ? "border-emerald-300/40 bg-emerald-300/10 text-zinc-50"
                        : "border-white/10 text-zinc-300 hover:bg-white/[0.04]",
                    )}
                  >
                    <div className="min-w-0 flex-1">
                      <div className="flex flex-wrap items-center gap-1.5 text-xs">
                        <span className="font-mono text-zinc-400">{item.reportDate}</span>
                        <span className="rounded bg-white/[0.06] px-1.5 py-0.5 text-[11px]">{reportTypeLabels[item.reportType]}</span>
                      </div>
                      <p className="mt-1 line-clamp-2 text-sm font-medium leading-snug sm:truncate">
                        {item.headline ?? (item.status === "GENERATING" ? "작성 중…" : "생성 실패")}
                      </p>
                    </div>
                    <span className="shrink-0 font-mono text-[11px] text-zinc-500">{item.createdAt.slice(0, 16).replace("T", " ")}</span>
                  </button>
                </li>
              ))}
            </ul>

            {hasNext ? (
              <div className="flex justify-center pt-1">
                <ActionButton
                  disabled={loadingMore}
                  onClick={() => void fetchPage(currentPage + 1, true)}
                >
                  {loadingMore ? "불러오는 중…" : `이전 브리핑 더보기 (${remainingCount}건 남음)`}
                </ActionButton>
              </div>
            ) : null}
          </div>
        </Panel>
      ) : null}

      {/* Briefing Generation Confirmation Popup */}
      {pendingGenerateType ? (
        <div
          className="fixed inset-0 z-50 flex items-end justify-center bg-black/70 p-0 backdrop-blur-sm sm:items-center sm:p-4"
          role="dialog"
          aria-modal="true"
          aria-labelledby="briefing-confirm-title"
          onClick={() => {
            if (!submitting) setPendingGenerateType(null);
          }}
        >
          <div
            className="w-full max-w-md rounded-t-2xl border border-white/15 bg-surface-900 p-5 pb-[max(1.25rem,env(safe-area-inset-bottom))] shadow-2xl sm:rounded-2xl sm:p-6"
            onClick={(e) => e.stopPropagation()}
          >
            <div className="mx-auto mb-3 h-1 w-10 rounded-full bg-white/20 sm:hidden" aria-hidden="true" />
            <h3 id="briefing-confirm-title" className="text-base font-semibold text-zinc-50 sm:text-lg">
              {generateMeta[pendingGenerateType].title}
            </h3>
            <p className="mt-2 text-xs leading-relaxed text-zinc-300 sm:text-sm">
              {generateMeta[pendingGenerateType].summary}
            </p>

            {discordConfigured ? (
              <label className="mt-4 flex cursor-pointer items-center gap-2 rounded-xl border border-white/10 bg-white/[0.03] px-3.5 py-2.5 text-xs text-zinc-200">
                <input
                  type="checkbox"
                  checked={notifyDiscord}
                  onChange={(e) => setNotifyDiscord(e.target.checked)}
                  className="rounded border-white/20 bg-surface-900"
                />
                <span>생성 완료 후 Discord로 알림 보내기</span>
              </label>
            ) : null}

            <p className="mt-3 text-[11px] text-zinc-500">
              예상 소요 시간: 약 15~30초 (Gemini AI 호출 · 완료 시 보관함에 자동 저장)
            </p>

            <div className="mt-5 grid grid-cols-2 gap-2.5 sm:flex sm:justify-end">
              <ActionButton
                disabled={submitting}
                onClick={() => setPendingGenerateType(null)}
              >
                취소
              </ActionButton>
              <ActionButton
                variant="primary"
                disabled={submitting}
                onClick={() => void handleConfirmGenerate()}
              >
                {submitting ? "요청 중…" : "생성하기"}
              </ActionButton>
            </div>
          </div>
        </div>
      ) : null}
    </div>
  );
}
