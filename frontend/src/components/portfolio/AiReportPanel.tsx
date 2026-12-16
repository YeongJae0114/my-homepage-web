import { useEffect, useState } from "react";
import { usePortfolioErrorHandler, usePortfolioResource } from "../../hooks/usePortfolioResource";
import { portfolioApi, type AiReportDetail, type ReportType } from "../../services/portfolioApi";
import { cn } from "../../utils/cn";
import { ActionButton, EmptyState, FormMessage, Panel } from "./fields";

const loadReports = () => portfolioApi.getAiReports();
const loadIntegrations = () => portfolioApi.getIntegrations();

const reportTypeLabels: Record<ReportType, string> = {
  ON_DEMAND: "수동 종합 진단",
  DAILY_BRIEF: "장 마감 일일 브리핑",
  WEEKLY: "주간 심층 리포트",
};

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
  if (stance.includes("양호")) return "border-emerald-300/30 bg-emerald-400/10 text-emerald-200";
  return "border-cyan-300/30 bg-cyan-400/10 text-cyan-200";
}

export function AiReportPanel() {
  const { data: reports, error: listError, reload: reloadList } = usePortfolioResource(loadReports);
  const { data: integrations } = usePortfolioResource(loadIntegrations);
  const handleError = usePortfolioErrorHandler();

  const [selectedId, setSelectedId] = useState<number | null>(null);
  const [detail, setDetail] = useState<AiReportDetail | null>(null);
  const [notifyDiscord, setNotifyDiscord] = useState(true);
  const [submitting, setSubmitting] = useState(false);
  const [message, setMessage] = useState<{ error?: string; success?: string }>({});

  const geminiConfigured = !!integrations?.gemini?.configured;
  const discordConfigured = !!integrations?.discord?.configured;
  const tossConfigured = !!integrations?.toss?.configured;

  const activeId = selectedId ?? reports?.[0]?.id ?? null;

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

  // Poll every 2 seconds while the selected report is GENERATING.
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
        // transient network hiccup during polling; next tick retries
      }
    }, 2000);
    return () => window.clearInterval(timer);
  }, [detail, reloadList]);

  async function handleGenerate() {
    setSubmitting(true);
    setMessage({});
    try {
      const created = await portfolioApi.generateAiReport("ON_DEMAND", discordConfigured && notifyDiscord);
      setSelectedId(created.id);
      setDetail(created);
      await reloadList();
      setMessage({ success: "AI 리포트 생성을 시작했습니다 (완료되면 자동으로 표시됩니다)." });
    } catch (err) {
      setMessage({ error: handleError(err) });
    } finally {
      setSubmitting(false);
    }
  }

  async function handleDelete(id: number) {
    if (!window.confirm("이 AI 리포트를 삭제할까요?")) return;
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
        title="Gemini AI 포트폴리오 리포트"
        description="보유 종목 비중·평단 대비 손익·KIS 시세와 토스 60일 캔들·유의사항을 결합해 정량 점검 리포트를 생성합니다. 평일 16:05 일일 브리핑과 토요일 10:00 주간 리포트가 자동 실행됩니다."
        actions={
          <div className="flex flex-wrap items-center gap-3">
            {discordConfigured ? (
              <label className="flex items-center gap-1.5 text-xs text-zinc-300">
                <input
                  type="checkbox"
                  checked={notifyDiscord}
                  onChange={(e) => setNotifyDiscord(e.target.checked)}
                  className="rounded border-white/20 bg-surface-900"
                />
                완료 시 Discord 전송
              </label>
            ) : null}
            <ActionButton
              variant="primary"
              disabled={!geminiConfigured || generating}
              onClick={handleGenerate}
              title={geminiConfigured ? "현재 포트폴리오 기준 AI 리포트 생성" : "GEMINI_API_KEY를 먼저 설정하세요"}
            >
              {generating ? "리포트 생성 중…" : "지금 AI 리포트 생성"}
            </ActionButton>
          </div>
        }
      >
        <div className="grid gap-4">
          <div className="flex flex-wrap gap-2 text-xs">
            <span className={cn("rounded border px-2.5 py-1", geminiConfigured ? "border-emerald-300/30 bg-emerald-300/10 text-emerald-200" : "border-white/10 text-zinc-500")}>
              Gemini AI: {geminiConfigured ? "연결됨" : "키 미설정 (GEMINI_API_KEY)"}
            </span>
            <span className={cn("rounded border px-2.5 py-1", tossConfigured ? "border-emerald-300/30 bg-emerald-300/10 text-emerald-200" : "border-white/10 text-zinc-500")}>
              토스 60일 캔들·유의사항: {tossConfigured ? "포함됨" : "미연결 (KIS 시세 기준 분석)"}
            </span>
            <span className={cn("rounded border px-2.5 py-1", discordConfigured ? "border-emerald-300/30 bg-emerald-300/10 text-emerald-200" : "border-white/10 text-zinc-500")}>
              Discord 푸시: {discordConfigured ? "연결됨" : "미연결"}
            </span>
          </div>

          <FormMessage error={message.error ?? listError} success={message.success} />

          {!detail && (!reports || reports.length === 0) ? (
            <EmptyState>
              {geminiConfigured
                ? "아직 생성된 AI 리포트가 없습니다. 우측 상단 '지금 AI 리포트 생성'을 눌러 첫 진단을 받아보세요."
                : "GitHub Secrets에 GEMINI_API_KEY를 등록하고 배포하면 AI 리포트 생성 및 장 마감 브리핑이 자동으로 활성화됩니다."}
            </EmptyState>
          ) : null}

          {detail ? (
            <div className="grid gap-5 rounded-lg border border-white/10 bg-white/[0.02] p-4 sm:p-5">
              <div className="flex flex-wrap items-start justify-between gap-3 border-b border-white/10 pb-3">
                <div>
                  <div className="flex flex-wrap items-center gap-2 text-xs text-zinc-400">
                    <span className="rounded bg-white/[0.06] px-2 py-0.5 text-zinc-200">{reportTypeLabels[detail.reportType]}</span>
                    <span>{detail.reportDate}</span>
                    <span>· {detail.marketDataSource === "TOSS_AND_KIS" ? "토스 캔들 + KIS 시세" : "KIS 시세 + 원장"}</span>
                    <span className="font-mono text-zinc-500">({detail.modelName})</span>
                  </div>
                  <h3 className="mt-2 text-lg font-semibold text-zinc-50">
                    {detail.status === "GENERATING"
                      ? "AI 리포트를 생성하고 있습니다…"
                      : detail.status === "FAILED"
                        ? "리포트 생성 실패"
                        : detail.headline}
                  </h3>
                </div>
                <ActionButton variant="danger" onClick={() => void handleDelete(detail.id)}>
                  삭제
                </ActionButton>
              </div>

              {detail.status === "GENERATING" ? (
                <p className="py-6 text-center text-sm text-zinc-400">
                  포트폴리오 비중과 종목별 시세 지표를 분석하는 중입니다 (보통 5~10초 소요)…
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
                        <span className="font-semibold text-zinc-100">시장 맥락: </span>
                        {detail.content.marketContext}
                      </p>
                    ) : null}
                  </div>

                  {detail.content.riskAlerts.length > 0 ? (
                    <div className="grid gap-2">
                      <h4 className="text-xs font-semibold uppercase tracking-wider text-zinc-400">주요 리스크 점검</h4>
                      <div className="grid gap-2 sm:grid-cols-2">
                        {detail.content.riskAlerts.map((risk, idx) => (
                          <div key={idx} className={cn("rounded-md border p-3 text-xs", severityStyle(risk.severity))}>
                            <p className="font-semibold">
                              [{risk.severity}] {risk.title}
                            </p>
                            <p className="mt-1 opacity-90">{risk.detail}</p>
                          </div>
                        ))}
                      </div>
                    </div>
                  ) : null}

                  {detail.content.holdingAnalyses.length > 0 ? (
                    <div className="grid gap-2">
                      <h4 className="text-xs font-semibold uppercase tracking-wider text-zinc-400">보유 종목별 진단</h4>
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
                            {item.watchPoint ? <p className="mt-1.5 text-xs text-zinc-400">점검: {item.watchPoint}</p> : null}
                          </div>
                        ))}
                      </div>
                    </div>
                  ) : null}

                  {detail.content.actionChecklist.length > 0 ? (
                    <div className="rounded-md border border-emerald-300/20 bg-emerald-300/[0.04] p-3.5">
                      <h4 className="text-xs font-semibold text-emerald-200">점검 체크리스트</h4>
                      <ul className="mt-2 grid gap-1.5 text-xs text-zinc-200">
                        {detail.content.actionChecklist.map((item, idx) => (
                          <li key={idx}>• {item}</li>
                        ))}
                      </ul>
                    </div>
                  ) : null}

                  <p className="text-xs text-zinc-500">
                    * AI 리포트는 보유 원장과 수집된 정량 시세 지표를 요약한 참고 자료이며, 특정 종목에 대한 매수·매도 권유가 아닙니다.
                  </p>
                </div>
              ) : null}
            </div>
          ) : null}
        </div>
      </Panel>

      {reports && reports.length > 1 ? (
        <Panel title="리포트 보관함" description="최근 생성된 AI 리포트 이력입니다 (최대 20건).">
          <ul className="grid gap-2 text-sm">
            {reports.map((item) => (
              <li key={item.id}>
                <button
                  type="button"
                  onClick={() => setSelectedId(item.id)}
                  className={cn(
                    "flex w-full flex-wrap items-center justify-between gap-2 rounded-md border px-3.5 py-2.5 text-left transition",
                    item.id === activeId
                      ? "border-emerald-300/40 bg-emerald-300/10 text-zinc-50"
                      : "border-white/10 hover:bg-white/[0.04] text-zinc-300",
                  )}
                >
                  <span className="min-w-0 truncate">
                    <span className="mr-2 font-mono text-xs text-zinc-400">{item.reportDate}</span>
                    <span className="mr-2 rounded bg-white/[0.06] px-1.5 py-0.5 text-xs">{reportTypeLabels[item.reportType]}</span>
                    {item.headline ?? (item.status === "GENERATING" ? "생성 중…" : "생성 실패")}
                  </span>
                  <span className="font-mono text-xs text-zinc-500">{item.createdAt.slice(0, 16).replace("T", " ")}</span>
                </button>
              </li>
            ))}
          </ul>
        </Panel>
      ) : null}
    </div>
  );
}
