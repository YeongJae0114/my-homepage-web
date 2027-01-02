import { useEffect, useState } from "react";
import { portfolioApi, type AttributionPeriod, type HoldingContribution, type PeriodAttribution } from "../../services/portfolioApi";
import { cn } from "../../utils/cn";
import { EmptyState, FormMessage, Panel } from "./fields";
import {
  ATTRIBUTION_PERIODS,
  decimalHintNumber,
  earnedIn,
  formatKrw,
  formatNumber,
  formatPercent,
  profitClassName,
  sessionLabel,
} from "./labels";

const MASK = "₩•••••";

type AttributionPanelProps = {
  attribution: PeriodAttribution | null | undefined;
  currentLabel: string;
  period: AttributionPeriod;
  onChangePeriod: (period: AttributionPeriod) => void;
  hidden: boolean;
  showDecimals: boolean;
  onSelectInstrument: (instrumentId: number) => void;
};

export function AttributionPanel({
  attribution,
  currentLabel,
  period,
  onChangePeriod,
  hidden,
  showDecimals,
  onSelectInstrument,
}: AttributionPanelProps) {
  const [historicalAttribution, setHistoricalAttribution] = useState<PeriodAttribution | null>(null);
  const [navLoading, setNavLoading] = useState(false);
  const [navError, setNavError] = useState<string | null>(null);

  useEffect(() => {
    setHistoricalAttribution(null);
    setNavError(null);
  }, [period]);

  const active = historicalAttribution ?? attribution;

  async function navigateTo(asOf: string | null) {
    if (!asOf) return;
    setNavLoading(true);
    setNavError(null);
    try {
      const loaded = await portfolioApi.getAttribution(period, asOf);
      setHistoricalAttribution(loaded.currentPeriod ? null : loaded);
    } catch {
      setNavError("이전 기간 결산 데이터를 불러오지 못했습니다.");
    } finally {
      setNavLoading(false);
    }
  }

  const money = (value: number | null | undefined) => (hidden ? MASK : formatKrw(value));
  const signedMoney = (value: number | null | undefined) => {
    if (hidden) return MASK;
    if (value == null) return "—";
    return value > 0 ? `+${formatKrw(value)}` : formatKrw(value);
  };

  const periodMeta = ATTRIBUTION_PERIODS.find((p) => p.id === period) ?? ATTRIBUTION_PERIODS[0];
  const allHoldings = active?.holdings ?? [];
  const closed = (item: HoldingContribution) => active != null && item.priceDate != null && item.priceDate <= active.baseDate;
  const outside = allHoldings.filter((item) => item.lastSessionKrw != null);
  // A stock that only adds 0 because its market was closed is listed once, under its own last market day.
  const holdings = allHoldings.filter((item) => item.lastSessionKrw == null || item.contributionKrw !== 0);
  const shownLabel = active?.currentPeriod ? currentLabel : active?.periodLabel ?? "";
  const accounts = active?.accounts ?? [];
  const maxAbsContribution = holdings.reduce(
    (max, item) => Math.max(max, Math.abs(item.contributionKrw)),
    0,
  );

  const topWinnerId = holdings.find((h) => h.contributionKrw > 0)?.instrumentId ?? null;
  const topLoserId = [...holdings].reverse().find((h) => h.contributionKrw < 0)?.instrumentId ?? null;

  const baseDateShort = active?.baseDate ? active.baseDate.slice(5).replace("-", "/") : "";
  const baselineCaption = active
    ? active.clampedToTrackingStart
      ? `기록 시작일(${baseDateShort}) 마감 시가 기준 · 이전 누적 평단 손익 미포함`
      : `${active.baseDate} 마감 ~ ${active.asOfDate} 마감 (${periodMeta.label})`
    : "기간별 종목·계좌 자산 증감 기여도";

  return (
    <Panel
      title="무엇 때문에 변했나?"
      description={baselineCaption}
      actions={
        <div className="grid w-full grid-cols-4 gap-1 rounded-lg border border-white/10 bg-white/[0.02] p-0.5 text-xs sm:flex sm:w-auto">
          {ATTRIBUTION_PERIODS.map((opt) => (
            <button
              key={opt.id}
              type="button"
              aria-pressed={period === opt.id}
              onClick={() => onChangePeriod(opt.id)}
              className={cn(
                "min-h-9 rounded-md px-2.5 py-1 font-medium transition sm:min-h-0",
                period === opt.id ? "bg-white/10 text-emerald-100" : "text-zinc-400 hover:text-zinc-100",
              )}
            >
              {opt.label}
            </button>
          ))}
        </div>
      }
    >
      {!active || !active.trackingStartDate ? (
        <EmptyState>거래 및 시세 기록이 쌓이면 기간별 자산 증감 원인이 자동으로 분석됩니다.</EmptyState>
      ) : (
        <div className={cn("grid gap-4 transition-opacity", navLoading && "opacity-60")}>
          {/* Historical Period Navigator (< Prev | Label | Next >) */}
          <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-white/[0.08] bg-white/[0.02] px-3 py-2 text-xs">
            <div className="flex items-center gap-1.5">
              <button
                type="button"
                disabled={navLoading || !active.prevAsOf}
                onClick={() => void navigateTo(active.prevAsOf)}
                aria-label="이전 기간 결산"
                title={active.prevAsOf ? `${active.prevAsOf} 마감 결산 보기` : "기록 시작일 이전 데이터가 없습니다"}
                className="inline-flex h-7 w-7 items-center justify-center rounded-lg border border-white/10 bg-white/[0.03] text-zinc-200 transition hover:bg-white/10 disabled:cursor-not-allowed disabled:opacity-35"
              >
                ‹
              </button>
              <span className="min-w-[8.5rem] text-center font-medium text-zinc-100">
                {active.periodLabel || periodMeta.label}
              </span>
              <button
                type="button"
                disabled={navLoading || !active.nextAsOf}
                onClick={() => void navigateTo(active.nextAsOf)}
                aria-label="다음 기간 결산"
                title={active.nextAsOf ? `${active.nextAsOf} 마감 결산 보기` : "가장 최근 기간입니다"}
                className="inline-flex h-7 w-7 items-center justify-center rounded-lg border border-white/10 bg-white/[0.03] text-zinc-200 transition hover:bg-white/10 disabled:cursor-not-allowed disabled:opacity-35"
              >
                ›
              </button>
            </div>
            <div className="flex items-center gap-2 text-xs text-zinc-400">
              <span className="font-mono">{active.baseDate} → {active.asOfDate}</span>
              {!active.currentPeriod ? (
                <button
                  type="button"
                  disabled={navLoading}
                  onClick={() => {
                    setHistoricalAttribution(null);
                    setNavError(null);
                  }}
                  className="rounded-md border border-emerald-300/30 bg-emerald-300/10 px-2 py-0.5 font-medium text-emerald-200 transition hover:bg-emerald-300/20"
                >
                  오늘로
                </button>
              ) : null}
            </div>
          </div>

          {navError ? <FormMessage error={navError} /> : null}
          {active.sessionNotice ? <p className="text-xs text-zinc-400">{active.sessionNotice}</p> : null}

          {/* Clamped Start Notice Badge (when requested 1W/1M/1Y precedes trackingStartDate) */}
          {active.clampedToTrackingStart ? (
            <div className="flex items-start gap-2 rounded-xl border border-cyan-300/20 bg-cyan-300/[0.05] px-3.5 py-2.5 text-xs leading-relaxed text-cyan-100/90">
              <span className="shrink-0">ℹ️</span>
              <span>
                초기 보유 내역을 <span className="font-mono font-medium">{active.trackingStartDate}</span>에 입력하셨기 때문에,
                과거 누적 손익이 섞이지 않도록 <span className="font-semibold">{baseDateShort} 마감 시가</span>부터의 순수 변동만 계산했습니다.
              </span>
            </div>
          ) : null}

          {/* 3-Component Decomposition Summary */}
          <div className="grid gap-2.5 rounded-xl border border-white/[0.08] bg-white/[0.02] p-3.5 sm:p-4">
            <div className="flex flex-wrap items-baseline justify-between gap-2">
              <span className="text-xs font-medium text-zinc-400">
                {earnedIn(shownLabel)} 투자로 번 돈
              </span>
              <div className="flex items-baseline gap-2 font-mono tabular-nums">
                <span className={cn("text-lg font-semibold sm:text-xl", profitClassName(active.investmentGain))}>
                  {signedMoney(active.investmentGain)}
                </span>
                {active.returnRate != null ? (
                  <span
                    className={cn("text-xs font-medium", profitClassName(active.returnRate))}
                  >
                    ({formatPercent(active.returnRate)})
                  </span>
                ) : null}
              </div>
            </div>

            <div className="grid grid-cols-2 gap-2 border-t border-white/[0.07] pt-3 text-xs">
              <div className="rounded-lg bg-white/[0.03] px-2.5 py-2">
                <span className="block text-xs text-zinc-400">📈 주가·환율</span>
                <span className={cn("mt-1 block truncate font-mono font-semibold tabular-nums", profitClassName(active.marketGain))}>
                  {signedMoney(active.marketGain)}
                </span>
              </div>
              <div className="rounded-lg bg-white/[0.03] px-2.5 py-2">
                <span className="block text-xs text-zinc-400">🎁 배당·이자</span>
                <span className={cn("mt-1 block truncate font-mono font-semibold tabular-nums", profitClassName(active.incomeGain))}>
                  {signedMoney(active.incomeGain)}
                </span>
              </div>
              {active.cashFxGain ? (
                <div className="col-span-2 flex items-baseline justify-between gap-2 rounded-lg bg-white/[0.03] px-2.5 py-2">
                  <span className="text-zinc-400">💵 이 중 달러 현금 환차손익</span>
                  <span className={cn("font-mono font-semibold tabular-nums", profitClassName(active.cashFxGain))}>{signedMoney(active.cashFxGain)}</span>
                </div>
              ) : null}
            </div>
          </div>

          {active.netContribution || active.boughtAmount || active.soldAmount ? (
            <div className="grid gap-2 rounded-xl border border-white/[0.08] bg-white/[0.02] p-3.5 text-xs sm:p-4">
              <span className="font-medium text-zinc-400">내가 움직인 돈 (번 돈에 넣지 않음)</span>
              <dl className="grid gap-2 sm:grid-cols-3">
                {[
                  { label: "💵 넣고 뺀 돈", value: signedMoney(active.netContribution) },
                  { label: "🛒 산 금액", value: money(active.boughtAmount) },
                  { label: "🏷️ 판 금액", value: money(active.soldAmount) },
                ].map((item) => (
                  <div key={item.label} className="flex flex-wrap items-baseline justify-between gap-x-2 gap-y-1 rounded-lg bg-white/[0.03] px-2.5 py-2">
                    <dt className="text-zinc-400">{item.label}</dt>
                    <dd className="font-mono font-semibold tabular-nums text-zinc-100">{item.value}</dd>
                  </div>
                ))}
              </dl>
              <p className="leading-relaxed text-zinc-400">
                순자산 {signedMoney(active.netWorthChange)} = 넣고 뺀 돈 {signedMoney(active.netContribution)} + 번 돈 {signedMoney(active.investmentGain)}
              </p>
            </div>
          ) : null}

          {/* Per-Holding Contribution Ranking (Consolidated Across Accounts) */}
          {holdings.length > 0 ? (
            <div className="grid gap-2">
              <div className="flex items-center justify-between text-xs text-zinc-400">
                <span className="font-medium text-zinc-300">종목별 기여도 (계좌 합산)</span>
                <span className="text-xs text-zinc-500">
                  {maxAbsContribution === 0 ? "시세 변동 대기 중" : "상승 빨강 · 하락 파랑"}
                </span>
              </div>
              <div className="grid gap-1.5">
                {holdings.map((item) => {
                  const ratio = maxAbsContribution > 0 ? Math.min(100, Math.round((Math.abs(item.contributionKrw) / maxAbsContribution) * 100)) : 0;
                  const isPos = item.contributionKrw > 0;
                  const isNeg = item.contributionKrw < 0;
                  const isTopWinner = item.instrumentId === topWinnerId;
                  const isTopLoser = item.instrumentId === topLoserId;

                  return (
                    <button
                      key={item.instrumentId}
                      type="button"
                      onClick={() => onSelectInstrument(item.instrumentId)}
                      className="grid gap-1.5 rounded-xl border border-white/[0.07] bg-white/[0.02] px-3.5 py-2.5 text-left transition hover:border-white/15 hover:bg-white/[0.04] active:scale-[0.99]"
                    >
                      <div className="flex items-start justify-between gap-3">
                        <div className="min-w-0">
                          <div className="flex flex-wrap items-center gap-1.5">
                            {isTopWinner ? <span className="text-xs" title="가장 많이 끌어올린 종목">🏆</span> : null}
                            {isTopLoser ? <span className="text-xs" title="가장 많이 깎아먹은 종목">📉</span> : null}
                            <span className="truncate text-[13px] font-semibold text-zinc-100">{item.name}</span>
                            {item.accountCount > 1 ? (
                              <span className="rounded bg-white/[0.06] px-1.5 py-0.5 text-xs text-zinc-400">
                                {item.accountCount}계좌 합산
                              </span>
                            ) : null}
                          </div>
                          <p className="mt-0.5 text-xs text-zinc-500">
                            <span title={decimalHintNumber(item.quantity, showDecimals, "주")}>{formatNumber(item.quantity, showDecimals)}주</span> · 평가 {money(item.endValueKrw)}
                          </p>
                        </div>
                        <div className="shrink-0 text-right font-mono tabular-nums">
                          <p className={cn("text-[13px] font-semibold", profitClassName(item.contributionKrw))}>
                            {signedMoney(item.contributionKrw)}
                          </p>
                          <p
                            className={cn("text-xs", profitClassName(item.returnRate))}
                          >
                            {closed(item) ? "장 전" : item.returnRate != null ? formatPercent(item.returnRate) : "—"}
                          </p>
                        </div>
                      </div>

                      {/* Centered Bidirectional Contribution Bar */}
                      <div className="grid grid-cols-2 items-center gap-0.5 pt-0.5" aria-hidden="true">
                        <div className="flex h-1.5 justify-end overflow-hidden rounded-l-full bg-white/[0.04]">
                          {isNeg && ratio > 0 ? (
                            <div className="h-full rounded-l-full bg-sky-400/80" style={{ width: `${Math.max(ratio, 4)}%` }} />
                          ) : null}
                        </div>
                        <div className="flex h-1.5 justify-start overflow-hidden rounded-r-full bg-white/[0.04]">
                          {isPos && ratio > 0 ? (
                            <div className="h-full rounded-r-full bg-rose-400/80" style={{ width: `${Math.max(ratio, 4)}%` }} />
                          ) : null}
                        </div>
                      </div>
                    </button>
                  );
                })}
              </div>
            </div>
          ) : null}

          {outside.length > 0 ? (
            <div className="grid gap-1.5 text-xs">
              <span className="font-medium text-zinc-300">합계에 안 들어간 종목 · 마지막 장 기준</span>
              {outside.map((item) => (
                <button
                  key={item.instrumentId}
                  type="button"
                  onClick={() => onSelectInstrument(item.instrumentId)}
                  className="flex items-center justify-between gap-3 rounded-xl border border-white/[0.07] bg-white/[0.02] px-3.5 py-2.5 text-left transition hover:border-white/15 hover:bg-white/[0.04]"
                >
                  <span className="min-w-0">
                    <span className="block truncate text-[13px] font-semibold text-zinc-100">{item.name}</span>
                    <span className="text-zinc-500">{item.priceDate ? sessionLabel(item.priceDate) : ""}</span>
                  </span>
                  <span className={cn("shrink-0 text-right font-mono tabular-nums", profitClassName(item.lastSessionKrw))}>
                    <span className="block text-[13px] font-semibold">{signedMoney(item.lastSessionKrw)}</span>
                    {formatPercent(item.lastSessionRate)}
                  </span>
                </button>
              ))}
            </div>
          ) : null}

          {/* Per-Account Contribution Comparison */}
          {accounts.length > 0 ? (
            <div className="grid gap-2 border-t border-white/[0.07] pt-3">
              <span className="text-xs font-medium text-zinc-400">계좌별 {shownLabel} 투자 손익</span>
              <div className="grid gap-2 sm:grid-cols-2">
                {accounts.map((acc) => (
                  <div
                    key={acc.accountId}
                    className="flex items-center justify-between gap-2 rounded-xl border border-white/[0.07] bg-white/[0.02] px-3.5 py-2.5 text-xs"
                  >
                    <div className="min-w-0">
                      <p className="truncate font-medium text-zinc-200">{acc.accountName}</p>
                      <p className="mt-0.5 font-mono text-xs text-zinc-500">
                        평가 {money(acc.endValueKrw)}
                        {acc.netFlowKrw !== 0 ? ` · 순입금 ${signedMoney(acc.netFlowKrw)}` : ""}
                      </p>
                    </div>
                    <div className="shrink-0 text-right font-mono tabular-nums">
                      <p className={cn("font-semibold", profitClassName(acc.investmentGainKrw))}>
                        {signedMoney(acc.investmentGainKrw)}
                      </p>
                      {acc.returnRate != null ? (
                        <p
                          className={cn("text-xs", profitClassName(acc.returnRate))}
                        >
                          {acc.investmentGainKrw === 0 ? "변동 없음" : formatPercent(acc.returnRate)}
                        </p>
                      ) : null}
                    </div>
                  </div>
                ))}
              </div>
            </div>
          ) : null}
        </div>
      )}
    </Panel>
  );
}
