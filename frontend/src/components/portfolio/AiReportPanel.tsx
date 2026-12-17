import { useEffect, useMemo, useState } from "react";
import { usePortfolioErrorHandler, usePortfolioResource } from "../../hooks/usePortfolioResource";
import { portfolioApi, type AiReportDetail, type ReportType } from "../../services/portfolioApi";
import { cn } from "../../utils/cn";
import { ActionButton, EmptyState, FormMessage, Panel } from "./fields";

const loadReports = () => portfolioApi.getAiReports();
const loadIntegrations = () => portfolioApi.getIntegrations();

type BriefingMarketFilter = "ALL" | "US" | "KR" | "WEEKLY";

const marketFilterTabs: { id: BriefingMarketFilter; label: string }[] = [
  { id: "ALL", label: "전체" },
  { id: "US", label: "🇺🇸 미장" },
  { id: "KR", label: "🇰🇷 국장" },
  { id: "WEEKLY", label: "☕ 주간" },
];

const reportTypeLabels: Record<ReportType, string> = {
  MORNING_BRIEF: "🇺🇸 미장 브리핑",
  DAILY_BRIEF: "🇰🇷 국장 브리핑",
  WEEKLY: "☕ 주말 전략 편지",
  ON_DEMAND: "🧑‍💼 종합 코칭",
};

function matchesMarketFilter(type: ReportType, filter: BriefingMarketFilter): boolean {
  if (filter === "ALL") return true;
  if (filter === "US") return type === "MORNING_BRIEF";
  if (filter === "KR") return type === "DAILY_BRIEF";
  return type === "WEEKLY" || type === "ON_DEMAND";
}

function severityStyle(severity: string) {
  switch (severity.toUpperCase()) {
    case "HIGH":
      return "border-rose-300/30 bg-rose-400/10 text-rose-200";
    case "MEDIUM":
      return "border-amber-300/30 bg-amber-400/10 text-amber-200";
    default:
      return "border-cyan-300/30 bg-cyan-400/10 text-cyan-200";
  }
}

function stanceStyle(stance: string) {
  if (stance.includes("주의")) return "border-amber-300/30 bg-amber-400/10 text-amber-200";
  if (stance.includes("양호") || stance.includes("긍정")) return "border-emerald-300/30 bg-emerald-300/10 text-emerald-200";
  return "border-cyan-300/30 bg-cyan-400/10 text-cyan-200";
}

type AiReportPanelProps = {
  onOpenCoach?: (prompt?: string) => void;
};

export function AiReportPanel({ onOpenCoach }: AiReportPanelProps) {
  const { data: reports, error: listError, reload: reloadList } = usePortfolioResource(loadReports);
  const { data: integrations } = usePortfolioResource(loadIntegrations);
  const handleError = usePortfolioErrorHandler();

  const [marketFilter, setMarketFilter] = useState<BriefingMarketFilter>("ALL");
  const [selectedId, setSelectedId] = useState<number | null>(null);
  const [detail, setDetail] = useState<AiReportDetail | null>(null);
  const [notifyDiscord, setNotifyDiscord] = useState(true);
  const [submitting, setSubmitting] = useState(false);
  const [message, setMessage] = useState<{ error?: string; success?: string }>({});

  const geminiConfigured = !!integrations?.gemini?.configured;
  const discordConfigured = !!integrations?.discord?.configured;
  const tossConfigured = !!integrations?.toss?.configured;

  const filteredReports = useMemo(
    () => (reports ?? []).filter((r) => matchesMarketFilter(r.reportType, marketFilter)),
    [reports, marketFilter],
  );

  const activeId =
    selectedId != null &&
    (filteredReports.some((r) => r.id === selectedId) ||
      (detail?.id === selectedId && matchesMarketFilter(detail.reportType, marketFilter)))
      ? selectedId
      : (filteredReports[0]?.id ?? null);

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
          await reloadList();
        }
      } catch {
        // retry on next tick
      }
    }, 2000);
    return () => window.clearInterval(timer);
  }, [detail, reloadList]);

  async function handleGenerate(type: ReportType) {
    setSubmitting(true);
    setMessage({});
    try {
      const created = await portfolioApi.generateAiReport(type, discordConfigured && notifyDiscord);
      if (marketFilter !== "ALL" && !matchesMarketFilter(type, marketFilter)) {
        setMarketFilter(type === "MORNING_BRIEF" ? "US" : type === "DAILY_BRIEF" ? "KR" : "WEEKLY");
      }
      setSelectedId(created.id);
      setDetail(created);
      await reloadList();
      setMessage({
        success:
          type === "MORNING_BRIEF"
            ? "🇺🇸 미장 브리핑(WSJ · 한경 글로벌 · 미국 ETF 4종) 생성을 시작했습니다."
            : "🇰🇷 국장 브리핑(한경 증권·경제 · 내 계좌 마감 진단) 생성을 시작했습니다.",
      });
    } catch (err) {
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
      await reloadList();
    } catch (err) {
      setMessage({ error: handleError(err) });
    }
  }

  const generating = submitting || detail?.status === "GENERATING";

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
                onClick={() => void handleGenerate("MORNING_BRIEF")}
                title="간밤 미국 4대 ETF + WSJ Markets/Business + 한경 글로벌 + 내 보유 종목 개장 전 포인트"
              >
                🇺🇸 미장 브리핑
              </ActionButton>
              <ActionButton
                variant="primary"
                disabled={!geminiConfigured || generating}
                onClick={() => void handleGenerate("DAILY_BRIEF")}
                title="오늘 한경 증권·경제 핵심 이슈 + 내 ISA/DC 계좌 마감 진단"
              >
                {generating ? "생성 중…" : "🇰🇷 국장 브리핑"}
              </ActionButton>
            </div>
          </div>
        }
      >
        <div className="grid gap-4">
          {/* US / KR / Weekly Market Filter Segmented Tabs */}
          <div className="grid grid-cols-4 gap-1 rounded-xl border border-white/10 bg-white/[0.02] p-1 sm:inline-flex sm:w-fit">
            {marketFilterTabs.map((tab) => {
              const count = (reports ?? []).filter((r) => matchesMarketFilter(r.reportType, tab.id)).length;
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

          <div className="flex flex-wrap gap-2 text-xs">
            <span className={cn("rounded border px-2.5 py-1", geminiConfigured ? "border-emerald-300/30 bg-emerald-300/10 text-emerald-200" : "border-white/10 text-zinc-500")}>
              Gemini AI: {geminiConfigured ? "연결됨" : "키 미설정"}
            </span>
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

          {!detail && filteredReports.length === 0 ? (
            <EmptyState>
              {geminiConfigured
                ? marketFilter === "ALL"
                  ? "아직 저장된 브리핑이 없습니다. 상단에서 '🇺🇸 미장 브리핑' 또는 '🇰🇷 국장 브리핑'을 눌러보세요."
                  : `선택한 분류(${marketFilterTabs.find((t) => t.id === marketFilter)?.label})에 저장된 브리핑이 아직 없습니다.`
                : "GitHub Secrets에 GEMINI_API_KEY를 등록하면 미장·국장·주말 자동 코칭 브리핑이 켜집니다."}
            </EmptyState>
          ) : null}

          {detail ? (
            <div className="grid gap-5 rounded-lg border border-white/10 bg-white/[0.02] p-4 sm:p-5">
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
                <FormMessage error={detail.errorMessage ?? "알 수 없는 오류로 생성에 실패했습니다."} />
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

                  {detail.content.riskAlerts.length > 0 ? (
                    <div className="grid gap-2">
                      <h4 className="text-xs font-semibold uppercase tracking-wider text-zinc-400">
                        {detail.reportType === "MORNING_BRIEF"
                          ? "🆕 간밤 새로 나온 미국 핵심 소식"
                          : detail.reportType === "DAILY_BRIEF"
                            ? "🆕 오늘 새로 나온 한국 핵심 소식"
                            : "🆕 새로 체크할 핵심 변화"}
                      </h4>
                      <div className="grid gap-2 sm:grid-cols-2">
                        {detail.content.riskAlerts.map((risk, idx) => (
                          <div key={idx} className={cn("rounded-md border p-3 text-xs", severityStyle(risk.severity))}>
                            <p className="font-semibold">{risk.title}</p>
                            <p className="mt-1 opacity-90">{risk.detail}</p>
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
                </div>
              ) : null}
            </div>
          ) : null}
        </div>
      </Panel>

      {filteredReports.length > 1 ? (
        <Panel
          title={`이전 브리핑 목록 (${marketFilterTabs.find((t) => t.id === marketFilter)?.label})`}
          description="최근 저장된 국장·미장·주간 브리핑입니다."
        >
          <ul className="grid gap-2 text-sm">
            {filteredReports.map((item) => (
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
        </Panel>
      ) : null}
    </div>
  );
}
