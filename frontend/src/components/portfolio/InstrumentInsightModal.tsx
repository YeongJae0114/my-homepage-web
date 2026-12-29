import { useCallback, useEffect, useState, type FormEvent } from "react";
import { CartesianGrid, ComposedChart, Line, ReferenceLine, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import { usePortfolioErrorHandler, usePortfolioResource } from "../../hooks/usePortfolioResource";
import { portfolioApi, type CandlePoint, type InsightRange, type TradeRecord } from "../../services/portfolioApi";
import { cn } from "../../utils/cn";
import { MetricCard } from "../common/MetricCard";
import { ActionButton, EmptyState, FormMessage, TextInput } from "./fields";
import { StockJudgementSection } from "./StockJudgementSection";
import { StockEventsSection } from "./StockEventsSection";
import { decimalHintNumber, formatNumber, formatPercent, profitClassName, transactionTypeLabels } from "./labels";

type InstrumentInsightModalProps = {
  instrumentId: number;
  accounts: { id: number; name: string }[];
  showDecimals?: boolean;
  onClose: () => void;
  onCreateAlert: (instrumentId: number) => void;
  onAskCoach?: (prompt: string) => void;
};

const tooltipStyle = "rounded-md border border-white/10 bg-surface-900/95 px-3 py-2 text-xs text-zinc-200 shadow-glow";
const INSIGHT_RANGES: { id: InsightRange; label: string }[] = [
  { id: "3M", label: "3개월" },
  { id: "6M", label: "6개월" },
  { id: "1Y", label: "1년" },
  { id: "ALL", label: "5년" },
];

function TradeReason({ trade, onSaved }: { trade: TradeRecord; onSaved: () => Promise<void> }) {
  const handleError = usePortfolioErrorHandler();
  const [draft, setDraft] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function save(event: FormEvent) {
    event.preventDefault();
    setSaving(true);
    setError(null);
    try {
      await portfolioApi.updateTransactionMemo(trade.id, draft ?? "");
      await onSaved();
      setDraft(null);
    } catch (caught) {
      setError(handleError(caught));
    } finally {
      setSaving(false);
    }
  }

  if (draft === null) {
    return (
      <button
        type="button"
        className="min-h-9 w-full text-left text-zinc-400 transition [overflow-wrap:anywhere] hover:text-zinc-100"
        onClick={() => setDraft(trade.memo ?? "")}
      >
        {trade.memo ? `이유: ${trade.memo} ✎` : "+ 이유 적기"}
      </button>
    );
  }
  return (
    <form className="grid w-full gap-2" onSubmit={save}>
      <TextInput
        autoFocus
        aria-label="사고판 이유"
        placeholder="예: 실적 개선 기대, 20% 오르면 절반 매도"
        maxLength={500}
        value={draft}
        onChange={(event) => setDraft(event.target.value)}
        onKeyDown={(event) => {
          if (event.key === "Escape") {
            event.stopPropagation();
            setDraft(null);
          }
        }}
      />
      <div className="flex gap-2">
        <ActionButton type="submit" variant="primary" disabled={saving}>
          {saving ? "저장 중…" : "저장"}
        </ActionButton>
        <ActionButton disabled={saving} onClick={() => setDraft(null)}>
          취소
        </ActionButton>
      </div>
      <FormMessage error={error} />
    </form>
  );
}

export function InstrumentInsightModal({ instrumentId, accounts, showDecimals = false, onClose, onCreateAlert, onAskCoach }: InstrumentInsightModalProps) {
  const [range, setRange] = useState<InsightRange>("3M");
  const loadInsight = useCallback(() => portfolioApi.getInstrumentInsight(instrumentId, range), [instrumentId, range]);
  const { data, error, loading, reload } = usePortfolioResource(loadInsight);

  useEffect(() => {
    function onKeyDown(event: KeyboardEvent) {
      if (event.key === "Escape") onClose();
    }
    window.addEventListener("keydown", onKeyDown);
    const isMobile = window.innerWidth < 640;
    const prevOverflow = document.body.style.overflow;
    if (isMobile) {
      document.body.style.overflow = "hidden";
    }
    return () => {
      window.removeEventListener("keydown", onKeyDown);
      if (isMobile) {
        document.body.style.overflow = prevOverflow;
      }
    };
  }, [onClose]);

  const unit = data?.tradingCurrency === "KRW" ? "원" : ` ${data?.tradingCurrency ?? ""}`;
  const metrics = data?.metrics;
  const spansMultipleYears =
    (data?.candles.length ?? 0) >= 2 &&
    data!.candles[0].date.slice(0, 4) !== data!.candles[data!.candles.length - 1].date.slice(0, 4);

  // Ensure Y-axis domain covers both candle closes and the owner's average buy price line.
  const allPrices = [
    ...(data?.candles.map((c) => c.close) ?? []),
    ...(data?.avgBuyPriceLocal != null ? [data.avgBuyPriceLocal] : []),
  ];
  const minY = allPrices.length > 0 ? Math.floor(Math.min(...allPrices) * 0.96) : 0;
  const maxY = allPrices.length > 0 ? Math.ceil(Math.max(...allPrices) * 1.04) : 100;

  return (
    <div
      className="animate-coach-backdrop sheet-viewport fixed inset-0 z-[60] flex items-end justify-center bg-black/60 backdrop-blur-[3px] sm:items-center sm:p-4"
      role="dialog"
      aria-modal="true"
      aria-label="종목 상세 인사이트"
      onClick={onClose}
    >
      <div
        className="animate-sheet-or-modal flex h-[90dvh] w-full flex-col overflow-hidden rounded-t-3xl border border-white/[0.12] bg-surface-950 shadow-[0_24px_80px_-16px_rgba(0,0,0,0.9)] sm:h-auto sm:max-h-[90dvh] sm:max-w-3xl sm:rounded-2xl"
        onClick={(event) => event.stopPropagation()}
      >
        <div className="flex justify-center pt-2.5 sm:hidden" aria-hidden="true">
          <span className="h-1 w-10 rounded-full bg-white/20" />
        </div>

        <div className="flex shrink-0 items-start justify-between gap-3 border-b border-white/10 px-4 pb-3.5 pt-2.5 sm:px-6 sm:pb-4 sm:pt-5">
          <div className="min-w-0">
            <div className="flex flex-wrap items-center gap-2">
              <h2 className="truncate text-base font-semibold text-zinc-50 sm:text-lg">{data?.name ?? "종목 인사이트"}</h2>
              {data ? (
                <span className="rounded bg-white/[0.06] px-2 py-0.5 font-mono text-xs text-zinc-400">
                  {data.market}/{data.symbol}
                </span>
              ) : null}
              {data ? (
                <span
                  className={`rounded px-2 py-0.5 text-xs ${
                    data.source === "TOSS"
                      ? "border border-emerald-300/30 bg-emerald-300/10 text-emerald-200"
                      : "border border-white/10 bg-white/[0.04] text-zinc-400"
                  }`}
                >
                  {data.source === "TOSS" ? "토스 시세" : "종가 기준"}
                </span>
              ) : null}
            </div>
            {data?.avgBuyPriceLocal != null ? (
              <p className="mt-1 text-xs text-zinc-400">
                보유 <span title={decimalHintNumber(data.holdingQuantity, showDecimals, "주")}>{formatNumber(data.holdingQuantity, showDecimals)}</span>주 · 평단{" "}
                <span title={decimalHintNumber(data.avgBuyPriceLocal, showDecimals, unit)} className="font-mono text-zinc-200">
                  {formatNumber(data.avgBuyPriceLocal, showDecimals)}
                  {unit}
                </span>
                {data.returnFromAvgPct != null ? (
                  <span className={`ml-1.5 font-mono ${profitClassName(data.returnFromAvgPct)}`}>
                    ({formatPercent(data.returnFromAvgPct)})
                  </span>
                ) : null}
              </p>
            ) : null}
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label="닫기"
            className="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg text-zinc-400 transition hover:bg-white/[0.07] hover:text-zinc-100"
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.9" className="h-4 w-4" aria-hidden="true">
              <path strokeLinecap="round" strokeLinejoin="round" d="M6 18 18 6M6 6l12 12" />
            </svg>
          </button>
        </div>

        <div className="coach-scroll min-h-0 flex-1 overflow-y-auto overscroll-contain px-4 py-4 sm:px-6 sm:py-5">
          <div className="grid gap-4 sm:gap-5">
          {loading && !data ? <p className="py-8 text-center text-sm text-zinc-500">종목 데이터를 불러오는 중…</p> : null}
          <FormMessage error={error} />

          {data && data.source !== "TOSS" ? (
            <p className="rounded-md border border-white/10 bg-white/[0.03] px-3.5 py-2.5 text-xs text-zinc-400">
              토스 시세를 받지 못해 한국투자증권 시세와 저장된 종가로 보여줍니다. 거래량, 투자 유의사항, 국내 수급은 빠질 수 있습니다.
            </p>
          ) : null}

          {data && data.warnings.length > 0 ? (
            <div className="rounded-md border border-amber-300/30 bg-amber-400/10 px-3.5 py-2.5 text-xs text-amber-200">
              <p className="font-semibold">⚠️ 투자 유의사항</p>
              <ul className="mt-1 list-inside list-disc">
                {data.warnings.map((warning, idx) => (
                  <li key={idx}>{warning}</li>
                ))}
              </ul>
            </div>
          ) : null}

          {data ? (
            <>
              <div className="rounded-lg border border-white/10 p-4">
                <div className="mb-3 flex flex-wrap items-center justify-between gap-2 text-xs text-zinc-400">
                  <div className="flex flex-wrap items-center gap-2">
                    <span>가격 추이 ({loading ? "불러오는 중…" : `${data.candles.length}거래일`})</span>
                    {data.periodReturnPct != null ? (
                      <span
                        className={cn("font-mono font-medium", profitClassName(data.periodReturnPct))}
                      >
                        {formatPercent(data.periodReturnPct)}
                      </span>
                    ) : null}
                  </div>
                  <div className="flex flex-wrap items-center gap-2">
                    <div className="inline-flex rounded-lg border border-white/10 bg-white/[0.02] p-0.5 text-xs">
                      {INSIGHT_RANGES.map((opt) => (
                        <button
                          key={opt.id}
                          type="button"
                          aria-pressed={range === opt.id}
                          onClick={() => setRange(opt.id)}
                          className={cn(
                            "rounded-md px-2 py-0.5 font-medium transition",
                            range === opt.id ? "bg-white/10 text-emerald-100" : "text-zinc-400 hover:text-zinc-100",
                          )}
                        >
                          {opt.label}
                        </button>
                      ))}
                    </div>
                  </div>
                </div>
                {(data.avgBuyPriceLocal != null || (data.periodHigh != null && data.periodLow != null)) ? (
                  <div className="mb-2 flex flex-wrap items-center justify-between gap-2 text-xs text-zinc-400">
                    {data.periodHigh != null && data.periodLow != null ? (
                      <span className="font-mono">
                        기간 고가 {formatNumber(data.periodHigh, showDecimals)}{unit} · 저가 {formatNumber(data.periodLow, showDecimals)}{unit}
                      </span>
                    ) : <span />}
                    {data.avgBuyPriceLocal != null ? (
                      <span className="flex items-center gap-1.5 text-amber-200">
                        <span className="inline-block h-0.5 w-4 border-t border-dashed border-amber-300" />
                        내 평균단가 {formatNumber(data.avgBuyPriceLocal, showDecimals)}
                        {unit}
                      </span>
                    ) : null}
                  </div>
                ) : null}
                {data.candles.length < 2 ? (
                  <EmptyState>증권사에서 과거 시세를 받지 못했습니다. 10분쯤 뒤에 다시 열어 주세요.</EmptyState>
                ) : (
                  <div className="h-48 w-full sm:h-56">
                    <ResponsiveContainer width="100%" height="100%">
                      <ComposedChart data={data.candles} margin={{ top: 8, right: 12, bottom: 0, left: 0 }}>
                        <CartesianGrid stroke="rgba(255,255,255,0.06)" vertical={false} />
                        <XAxis
                          dataKey="date"
                          tickFormatter={(d: string) => (spansMultipleYears ? `${d.slice(2, 4)}.${d.slice(5, 7)}` : d.slice(5))}
                          tick={{ fill: "#71717a", fontSize: 11 }}
                          axisLine={false}
                          tickLine={false}
                          minTickGap={24}
                        />
                        <YAxis
                          domain={[minY, maxY]}
                          width={64}
                          tick={{ fill: "#71717a", fontSize: 11 }}
                          tickFormatter={(v: number) => formatNumber(v)}
                          axisLine={false}
                          tickLine={false}
                        />
                        <Tooltip
                          content={({ active, payload }) => {
                            const point = payload?.[0]?.payload as CandlePoint | undefined;
                            if (!active || !point) return null;
                            return (
                              <div className={tooltipStyle}>
                                <p className="mb-1 text-zinc-400">{point.date}</p>
                                <p>
                                  종가 {formatNumber(point.close, true)}
                                  {unit}
                                </p>
                                {point.high !== point.low ? (
                                  <p className="text-zinc-400">
                                    고가 {formatNumber(point.high, true)} · 저가 {formatNumber(point.low, true)}
                                  </p>
                                ) : null}
                                {point.volume ? <p className="text-zinc-400">거래량 {formatNumber(point.volume)}</p> : null}
                              </div>
                            );
                          }}
                        />
                        {data.avgBuyPriceLocal != null ? (
                          <ReferenceLine y={data.avgBuyPriceLocal} stroke="#fcd34d" strokeDasharray="4 4" strokeWidth={1.5} />
                        ) : null}
                        <Line type="monotone" dataKey="close" stroke="#67e8f9" strokeWidth={2} dot={data.candles.length <= 20} isAnimationActive={false} />
                      </ComposedChart>
                    </ResponsiveContainer>
                  </div>
                )}
              </div>

              <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
                <MetricCard
                  label="최근 등락 (5일 / 20일)"
                  value={formatPercent(metrics?.return5dPct ?? null)}
                  valueClassName={profitClassName(metrics?.return5dPct ?? null)}
                  detail={`20일 ${formatPercent(metrics?.return20dPct ?? null)} · 60일 ${formatPercent(metrics?.return60dPct ?? null)}`}
                />
                <MetricCard
                  label="20일선 이격도"
                  value={formatPercent(metrics?.ma20DisparityPct ?? null)}
                  valueClassName={profitClassName(metrics?.ma20DisparityPct ?? null)}
                  detail={metrics?.ma20 != null ? `MA20 ${formatNumber(metrics.ma20, showDecimals)}${unit}` : "20거래일 이상 필요"}
                />
                <MetricCard
                  label="60일 고점 대비 낙폭"
                  value={formatPercent(metrics?.drawdownFromHigh60dPct ?? null)}
                  valueClassName={profitClassName(metrics?.drawdownFromHigh60dPct ?? null)}
                  detail={metrics?.high60d != null ? `60일 최고 ${formatNumber(metrics.high60d, showDecimals)}${unit}` : "—"}
                />
                <MetricCard
                  label="거래량 배수 (20일 평균)"
                  value={metrics?.volumeRatio20d != null ? `${formatNumber(metrics.volumeRatio20d, showDecimals)}x` : "—"}
                  detail={metrics?.return1dPct != null ? `전일 대비 ${formatPercent(metrics.return1dPct)}` : "거래량 데이터 대기"}
                />
              </div>

              {data.investorFlow ? (
                <div className="rounded-md border border-white/10 px-4 py-3 text-xs text-zinc-300">
                  <span className="font-medium text-zinc-100">수급 동향 ({data.investorFlow.date ?? "최근"}): </span>
                  외국인 {formatNumber(data.investorFlow.foreignerNetBuy)} · 기관 {formatNumber(data.investorFlow.institutionNetBuy)} · 개인{" "}
                  {formatNumber(data.investorFlow.individualNetBuy)}
                </div>
              ) : null}

              <StockJudgementSection key={`judgement-${instrumentId}`} instrumentId={instrumentId} facts={data.facts ?? []} />

              <StockEventsSection key={instrumentId} instrumentId={instrumentId} />

              {data.trades?.length ? (
                <section className="rounded-lg border border-white/10 p-4" aria-label="내 매매 기록">
                  <h3 className="text-sm font-medium text-zinc-100">내 매매 기록 ({data.trades.length}건)</h3>
                  <ul className="mt-2 divide-y divide-white/5 text-xs">
                    {data.trades.map((trade, index) => {
                      const before = data.trades?.[index + 1]?.avgPriceAfter;
                      const after = trade.avgPriceAfter;
                      const exact = showDecimals || data.tradingCurrency !== "KRW";
                      return (
                        <li key={trade.id} className="flex flex-wrap items-baseline justify-between gap-x-4 gap-y-1 py-2.5">
                          <span className="text-zinc-400">
                            <span className="font-mono tabular-nums">{trade.date}</span>{" "}
                            <span className="font-medium text-zinc-100">{transactionTypeLabels[trade.type]}</span>{" "}
                            <span className="font-mono tabular-nums text-zinc-100">
                              {formatNumber(trade.quantity, true)}주 × {formatNumber(trade.price, true)}
                              {unit}
                            </span>{" "}
                            {accounts.find((account) => account.id === trade.accountId)?.name}
                          </span>
                          <span className="ml-auto font-mono tabular-nums text-amber-200">
                            {after == null
                              ? "전량 매도"
                              : `평단 ${before != null && before !== after ? `${formatNumber(before, exact)} → ` : ""}${formatNumber(after, exact)}${unit}`}
                          </span>
                          <TradeReason trade={trade} onSaved={reload} />
                        </li>
                      );
                    })}
                  </ul>
                  <p className="mt-2 text-xs text-zinc-500">평단은 모든 계좌를 합친 값이며 수수료는 빼고 계산합니다.</p>
                </section>
              ) : null}
            </>
          ) : null}
          </div>
        </div>

        {/* Sticky Bottom CTA Bar */}
        {data ? (
          <div className="flex shrink-0 flex-wrap items-center justify-between gap-2 border-t border-white/10 bg-surface-950/95 px-4 pb-[max(0.875rem,env(safe-area-inset-bottom))] pt-3 sm:px-6 sm:pb-4">
            <span className="hidden text-xs text-zinc-500 sm:inline">
              목표가 알림을 걸거나 전담 코치에게 이 종목 대응 전략을 물어볼 수 있습니다.
            </span>
            <div className="grid w-full grid-cols-2 gap-2 sm:flex sm:w-auto">
              {onAskCoach ? (
                <ActionButton
                  onClick={() => {
                    onAskCoach(
                      `내가 보유한 ${data.name}(${data.symbol})의 현재 평단, 비중, 최근 추세를 보고 앞으로 유지·분할매수·비중조절 중 어떤 전략이 좋을지 Option A/B로 조언해 줘.`,
                    );
                    onClose();
                  }}
                >
                  💬 코치 조언
                </ActionButton>
              ) : null}
              <ActionButton
                variant="primary"
                className={!onAskCoach ? "col-span-2" : undefined}
                onClick={() => {
                  onCreateAlert(data.instrumentId);
                  onClose();
                }}
              >
                알림 추가 →
              </ActionButton>
            </div>
          </div>
        ) : null}
      </div>
    </div>
  );
}
