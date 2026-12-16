import { useCallback, useEffect } from "react";
import { CartesianGrid, ComposedChart, Line, ReferenceLine, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import { usePortfolioResource } from "../../hooks/usePortfolioResource";
import { portfolioApi, type CandlePoint } from "../../services/portfolioApi";
import { MetricCard } from "../common/MetricCard";
import { ActionButton, EmptyState, FormMessage } from "./fields";
import { formatNumber, formatPercent, profitClassName } from "./labels";

type InstrumentInsightModalProps = {
  instrumentId: number;
  onClose: () => void;
  onCreateAlert: (instrumentId: number) => void;
  onAskCoach?: (prompt: string) => void;
};

const tooltipStyle = "rounded-md border border-white/10 bg-surface-900/95 px-3 py-2 text-xs text-zinc-200 shadow-glow";

export function InstrumentInsightModal({ instrumentId, onClose, onCreateAlert, onAskCoach }: InstrumentInsightModalProps) {
  const loadInsight = useCallback(() => portfolioApi.getInstrumentInsight(instrumentId), [instrumentId]);
  const { data, error, loading } = usePortfolioResource(loadInsight);

  useEffect(() => {
    function onKeyDown(event: KeyboardEvent) {
      if (event.key === "Escape") onClose();
    }
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [onClose]);

  const unit = data?.tradingCurrency === "KRW" ? "원" : ` ${data?.tradingCurrency ?? ""}`;
  const metrics = data?.metrics;

  // Ensure Y-axis domain covers both candle closes and the owner's average buy price line.
  const allPrices = [
    ...(data?.candles.map((c) => c.close) ?? []),
    ...(data?.avgBuyPriceLocal != null ? [data.avgBuyPriceLocal] : []),
  ];
  const minY = allPrices.length > 0 ? Math.floor(Math.min(...allPrices) * 0.96) : 0;
  const maxY = allPrices.length > 0 ? Math.ceil(Math.max(...allPrices) * 1.04) : 100;

  return (
    <div
      className="animate-coach-backdrop fixed inset-0 z-50 flex items-center justify-center bg-black/60 p-4 backdrop-blur-[3px]"
      role="dialog"
      aria-modal="true"
      aria-label="종목 상세 인사이트"
      onClick={onClose}
    >
      <div
        className="animate-modal-pop coach-scroll max-h-[90vh] w-full max-w-3xl overflow-y-auto rounded-2xl border border-white/[0.12] bg-surface-950/95 p-5 shadow-[0_24px_80px_-16px_rgba(0,0,0,0.9)] backdrop-blur-2xl sm:p-6"
        onClick={(event) => event.stopPropagation()}
      >
        <div className="flex flex-wrap items-start justify-between gap-3 border-b border-white/10 pb-4">
          <div>
            <div className="flex flex-wrap items-center gap-2">
              <h2 className="text-lg font-semibold text-zinc-50">{data?.name ?? "종목 인사이트"}</h2>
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
                  {data.source === "TOSS" ? "토스 API 60일 일봉" : "저장된 시세 이력"}
                </span>
              ) : null}
            </div>
            {data?.avgBuyPriceLocal != null ? (
              <p className="mt-1 text-xs text-zinc-400">
                보유 {formatNumber(data.holdingQuantity)}주 · 내 평균단가{" "}
                <span className="font-mono text-zinc-200">
                  {formatNumber(data.avgBuyPriceLocal)}
                  {unit}
                </span>
                {data.returnFromAvgPct != null ? (
                  <span className={`ml-2 font-mono ${profitClassName(data.returnFromAvgPct)}`}>
                    ({formatPercent(data.returnFromAvgPct)})
                  </span>
                ) : null}
              </p>
            ) : null}
          </div>
          <ActionButton variant="ghost" onClick={onClose}>
            닫기
          </ActionButton>
        </div>

        <div className="mt-5 grid gap-5">
          {loading && !data ? <p className="py-8 text-center text-sm text-zinc-500">종목 데이터를 불러오는 중…</p> : null}
          <FormMessage error={error} />

          {data && data.source !== "TOSS" ? (
            <p className="rounded-md border border-white/10 bg-white/[0.03] px-3.5 py-2.5 text-xs text-zinc-400">
              토스증권 Open API 키(`TOSS_CLIENT_ID`, `TOSS_CLIENT_SECRET`)를 등록하면 60일 일봉 추세, 투자 유의사항, 국내 수급 동향이 자동으로 표시됩니다. 현재는 DB에 수집된 시세 이력을 보여줍니다.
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
                  <span>가격 추이 ({data.candles.length}거래일)</span>
                  {data.avgBuyPriceLocal != null ? (
                    <span className="flex items-center gap-1.5 text-amber-200">
                      <span className="inline-block h-0.5 w-4 border-t border-dashed border-amber-300" />
                      내 평균단가 {formatNumber(data.avgBuyPriceLocal)}
                      {unit}
                    </span>
                  ) : null}
                </div>
                {data.candles.length < 2 ? (
                  <EmptyState>표시할 일별 시세가 아직 충분하지 않습니다 (2일 이상 누적 시 차트 표시).</EmptyState>
                ) : (
                  <div className="h-56 w-full">
                    <ResponsiveContainer width="100%" height="100%">
                      <ComposedChart data={data.candles} margin={{ top: 8, right: 12, bottom: 0, left: 0 }}>
                        <CartesianGrid stroke="rgba(255,255,255,0.06)" vertical={false} />
                        <XAxis
                          dataKey="date"
                          tickFormatter={(d: string) => d.slice(5)}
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
                                  종가 {formatNumber(point.close)}
                                  {unit}
                                </p>
                                {point.high !== point.low ? (
                                  <p className="text-zinc-400">
                                    고가 {formatNumber(point.high)} · 저가 {formatNumber(point.low)}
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
                  detail={metrics?.ma20 != null ? `MA20 ${formatNumber(metrics.ma20)}${unit}` : "20거래일 이상 필요"}
                />
                <MetricCard
                  label="60일 고점 대비 낙폭"
                  value={formatPercent(metrics?.drawdownFromHigh60dPct ?? null)}
                  valueClassName={profitClassName(metrics?.drawdownFromHigh60dPct ?? null)}
                  detail={metrics?.high60d != null ? `60일 최고 ${formatNumber(metrics.high60d)}${unit}` : "—"}
                />
                <MetricCard
                  label="거래량 배수 (20일 평균)"
                  value={metrics?.volumeRatio20d != null ? `${metrics.volumeRatio20d}x` : "—"}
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

              <div className="flex flex-wrap items-center justify-between gap-3 border-t border-white/10 pt-4">
                <span className="text-xs text-zinc-500">목표가 알림을 걸거나 전담 코치에게 이 종목 대응 전략을 물어볼 수 있습니다.</span>
                <div className="flex flex-wrap gap-2">
                  {onAskCoach ? (
                    <ActionButton
                      onClick={() => {
                        onAskCoach(
                          `내가 보유한 ${data.name}(${data.symbol})의 현재 평단, 비중, 최근 추세를 보고 앞으로 유지·분할매수·비중조절 중 어떤 전략이 좋을지 Option A/B로 조언해 줘.`,
                        );
                        onClose();
                      }}
                    >
                      💬 이 종목 코치 조언
                    </ActionButton>
                  ) : null}
                  <ActionButton
                    variant="primary"
                    onClick={() => {
                      onCreateAlert(data.instrumentId);
                      onClose();
                    }}
                  >
                    이 종목 알림 추가 →
                  </ActionButton>
                </div>
              </div>
            </>
          ) : null}
        </div>
      </div>
    </div>
  );
}
