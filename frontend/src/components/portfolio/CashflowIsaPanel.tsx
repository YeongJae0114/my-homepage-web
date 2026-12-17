import { useCallback, useState } from "react";
import { Bar, BarChart, CartesianGrid, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import { usePortfolioResource } from "../../hooks/usePortfolioResource";
import { portfolioApi, type MonthlyCashflow } from "../../services/portfolioApi";
import { cn } from "../../utils/cn";
import { ActionButton, EmptyState, FormMessage, Panel } from "./fields";
import {
  decimalHintPercent,
  formatKrw,
  formatNumber,
  formatPercent,
  profitClassName,
  todayInSeoul,
} from "./labels";

const MASK = "₩•••••";
const tooltipStyle = "rounded-md border border-white/10 bg-surface-900/95 px-3 py-2 text-xs text-zinc-200 shadow-glow";

function compactKrw(value: number): string {
  const abs = Math.abs(value);
  if (abs >= 100_000_000) return `${(value / 100_000_000).toFixed(1)}억`;
  if (abs >= 10_000) return `${Math.round(value / 10_000).toLocaleString("ko-KR")}만`;
  return value.toLocaleString("ko-KR");
}

function clampPct(value: number, limit: number): number {
  if (limit <= 0) return 0;
  return Math.max(0, Math.min(100, (value / limit) * 100));
}

type CashflowIsaPanelProps = {
  hidden: boolean;
  showDecimals: boolean;
  onRecordDividend: () => void;
  onSelectInstrument: (instrumentId: number) => void;
};

export function CashflowIsaPanel({
  hidden,
  showDecimals,
  onRecordDividend,
  onSelectInstrument,
}: CashflowIsaPanelProps) {
  const currentYear = Number(todayInSeoul().slice(0, 4));
  const [year, setYear] = useState(currentYear);
  const loadCashflow = useCallback(() => portfolioApi.getCashflow(year), [year]);
  const { data, error, loading } = usePortfolioResource(loadCashflow);

  const money = (value: number | null | undefined) => (hidden ? MASK : formatKrw(value));
  const years = data?.availableYears ?? [currentYear];
  const yearIndex = years.indexOf(year);
  const prevYear = yearIndex >= 0 && yearIndex + 1 < years.length ? years[yearIndex + 1] : null;
  const nextYear = yearIndex > 0 ? years[yearIndex - 1] : null;

  const summary = data?.summary;
  const isa = data?.isa;
  const hasCashflowThisYear = (summary?.yearEventCount ?? 0) > 0;

  return (
    <Panel
      title="배당·이자 현금흐름 & ISA 절세"
      description="매월 들어오는 배당·분배금·이자와 ISA 비과세·납입한도를 한눈에 추적합니다."
      actions={
        <div className="flex items-center gap-1.5 text-xs">
          <button
            type="button"
            disabled={loading || prevYear == null}
            onClick={() => prevYear != null && setYear(prevYear)}
            aria-label="이전 연도"
            className="inline-flex h-7 w-7 items-center justify-center rounded-lg border border-white/10 bg-white/[0.03] text-zinc-200 transition hover:bg-white/10 disabled:cursor-not-allowed disabled:opacity-35"
          >
            ‹
          </button>
          <span className="min-w-[4.5rem] text-center font-mono font-medium text-zinc-100">{year}년</span>
          <button
            type="button"
            disabled={loading || nextYear == null}
            onClick={() => nextYear != null && setYear(nextYear)}
            aria-label="다음 연도"
            className="inline-flex h-7 w-7 items-center justify-center rounded-lg border border-white/10 bg-white/[0.03] text-zinc-200 transition hover:bg-white/10 disabled:cursor-not-allowed disabled:opacity-35"
          >
            ›
          </button>
        </div>
      }
    >
      <div className="grid gap-5">
        <FormMessage error={error} />

        {loading && !data ? (
          <div className="grid gap-3">
            <div className="grid grid-cols-3 gap-2">
              <div className="h-16 animate-pulse rounded-xl bg-white/[0.04]" />
              <div className="h-16 animate-pulse rounded-xl bg-white/[0.04]" />
              <div className="h-16 animate-pulse rounded-xl bg-white/[0.04]" />
            </div>
            <div className="h-44 animate-pulse rounded-xl bg-white/[0.03]" />
          </div>
        ) : null}

        {data && summary ? (
          <div className={cn("grid gap-5", isa ? "lg:grid-cols-2" : "")}>
            {/* Left: Dividend & Interest Cashflow */}
            <div className="grid content-start gap-4">
              <div className="grid grid-cols-3 gap-2 text-xs">
                <div className="rounded-xl border border-white/[0.08] bg-white/[0.02] p-3">
                  <span className="block text-[11px] text-zinc-400">{year}년 수령액</span>
                  <span className="mt-1 block truncate font-mono text-sm font-semibold tabular-nums text-emerald-200 sm:text-base">
                    {money(summary.yearTotalNetKrw)}
                  </span>
                  {summary.yearOverYearPct != null ? (
                    <span
                      title={decimalHintPercent(summary.yearOverYearPct, showDecimals)}
                      className={cn("mt-0.5 block font-mono text-[10px]", profitClassName(summary.yearOverYearPct))}
                    >
                      전년 대비 {formatPercent(summary.yearOverYearPct, showDecimals)}
                    </span>
                  ) : (
                    <span className="mt-0.5 block text-[10px] text-zinc-500">{summary.yearEventCount}건 수령</span>
                  )}
                </div>
                <div className="rounded-xl border border-white/[0.08] bg-white/[0.02] p-3">
                  <span className="block text-[11px] text-zinc-400">월평균 현금흐름</span>
                  <span className="mt-1 block truncate font-mono text-sm font-semibold tabular-nums text-zinc-100 sm:text-base">
                    {money(summary.yearMonthlyAverageKrw)}
                  </span>
                  <span className="mt-0.5 block text-[10px] text-zinc-500">세후 기준</span>
                </div>
                <div className="rounded-xl border border-white/[0.08] bg-white/[0.02] p-3">
                  <span className="block text-[11px] text-zinc-400">전체 누적 수령</span>
                  <span className="mt-1 block truncate font-mono text-sm font-semibold tabular-nums text-cyan-200 sm:text-base">
                    {money(summary.allTimeTotalNetKrw)}
                  </span>
                  <span className="mt-0.5 block text-[10px] text-zinc-500">
                    {year}년 세금 {money(summary.yearTotalTaxKrw)}
                  </span>
                </div>
              </div>

              {hasCashflowThisYear ? (
                <div className="rounded-xl border border-white/[0.08] bg-white/[0.02] p-3.5">
                  <div className="mb-2 flex items-center justify-between text-xs text-zinc-400">
                    <span>월별 배당·이자 추이</span>
                    <span className="flex items-center gap-3 text-[11px]">
                      <span className="flex items-center gap-1">
                        <span className="h-2 w-2 rounded-sm bg-emerald-300" /> 배당
                      </span>
                      <span className="flex items-center gap-1">
                        <span className="h-2 w-2 rounded-sm bg-cyan-300" /> 이자
                      </span>
                    </span>
                  </div>
                  <div className="h-44 w-full">
                    <ResponsiveContainer width="100%" height="100%">
                      <BarChart data={data.monthly} margin={{ top: 8, right: 6, bottom: 0, left: 0 }}>
                        <CartesianGrid stroke="rgba(255,255,255,0.06)" vertical={false} />
                        <XAxis
                          dataKey="month"
                          tickFormatter={(m: number) => `${m}월`}
                          tick={{ fill: "#71717a", fontSize: 11 }}
                          axisLine={false}
                          tickLine={false}
                        />
                        <YAxis
                          width={hidden ? 8 : 48}
                          tick={hidden ? false : { fill: "#71717a", fontSize: 11 }}
                          tickFormatter={compactKrw}
                          axisLine={false}
                          tickLine={false}
                        />
                        <Tooltip
                          cursor={{ fill: "rgba(255,255,255,0.04)" }}
                          content={({ active, payload }) => {
                            const pt = payload?.[0]?.payload as MonthlyCashflow | undefined;
                            if (!active || !pt) return null;
                            return (
                              <div className={tooltipStyle}>
                                <p className="mb-1 text-zinc-400">
                                  {year}년 {pt.month}월
                                </p>
                                <p>합계 {money(pt.totalNetKrw)}</p>
                                {pt.dividendKrw > 0 ? <p className="text-emerald-200">배당 {money(pt.dividendKrw)}</p> : null}
                                {pt.interestKrw > 0 ? <p className="text-cyan-200">이자 {money(pt.interestKrw)}</p> : null}
                                {pt.taxKrw > 0 ? <p className="text-zinc-400">원천징수세 {money(pt.taxKrw)}</p> : null}
                              </div>
                            );
                          }}
                        />
                        <Bar dataKey="dividendKrw" stackId="cashflow" fill="#6ee7b7" radius={[3, 3, 0, 0]} isAnimationActive={false} />
                        <Bar dataKey="interestKrw" stackId="cashflow" fill="#67e8f9" radius={[3, 3, 0, 0]} isAnimationActive={false} />
                      </BarChart>
                    </ResponsiveContainer>
                  </div>
                </div>
              ) : (
                <EmptyState>
                  <div className="grid justify-items-center gap-3 py-1">
                    <p>
                      {year}년에 기록된 배당·분배금·이자 내역이 아직 없습니다.
                      <br />
                      거래 기록에서 배당을 입력하면 월별 현금흐름과 절세액이 자동으로 집계됩니다.
                    </p>
                    <ActionButton onClick={onRecordDividend}>+ 배당 · 이자 기록하기</ActionButton>
                  </div>
                </EmptyState>
              )}

              {data.byInstrument.length > 0 ? (
                <div className="grid gap-1.5">
                  <p className="text-xs font-medium text-zinc-300">종목별 배당 기여 ({year}년)</p>
                  <ul className="grid gap-1.5">
                    {data.byInstrument.slice(0, 6).map((item) => (
                      <li key={item.instrumentId}>
                        <button
                          type="button"
                          onClick={() => onSelectInstrument(item.instrumentId)}
                          className="flex w-full items-center justify-between gap-3 rounded-xl border border-white/[0.07] bg-white/[0.02] px-3 py-2 text-left text-xs transition hover:border-white/15 hover:bg-white/[0.04]"
                        >
                          <div className="min-w-0">
                            <p className="truncate font-medium text-zinc-100">{item.name}</p>
                            <p className="text-[11px] text-zinc-500">
                              {item.paymentCount}회 수령
                              {item.weightPct != null ? ` · 비중 ${formatPercent(item.weightPct, showDecimals).replace("+", "")}` : ""}
                            </p>
                          </div>
                          <span className="shrink-0 font-mono font-semibold tabular-nums text-emerald-200">
                            {money(item.totalNetKrw)}
                          </span>
                        </button>
                      </li>
                    ))}
                  </ul>
                </div>
              ) : null}
            </div>

            {/* Right: Korean ISA Tax-Free & Contribution Limit Tracker */}
            {isa ? (
              <div className="grid content-start gap-3.5 rounded-xl border border-emerald-300/20 bg-emerald-300/[0.03] p-4">
                <div className="flex flex-wrap items-start justify-between gap-2">
                  <div>
                    <div className="flex flex-wrap items-center gap-1.5">
                      <span className="text-sm font-semibold text-zinc-50">🛡️ {isa.accountName}</span>
                      <span className="rounded-full border border-emerald-300/30 bg-emerald-300/10 px-2 py-0.5 text-[10px] font-medium text-emerald-200">
                        {isa.benefitType === "LOW_INCOME" ? "서민형 · 400만 비과세" : "일반형 · 200만 비과세"}
                      </span>
                    </div>
                    <p className="mt-0.5 text-[11px] text-zinc-400">
                      배당·이자 + 기타 ETF(해외지수 등) 실현손익 통산 기준
                    </p>
                  </div>
                  {isa.daysUntilMandatoryMaturity != null ? (
                    <span
                      className={cn(
                        "rounded-lg border px-2.5 py-1 font-mono text-[11px] font-medium",
                        isa.daysUntilMandatoryMaturity <= 0
                          ? "border-emerald-300/35 bg-emerald-300/15 text-emerald-200"
                          : "border-cyan-300/25 bg-cyan-300/10 text-cyan-200",
                      )}
                    >
                      {isa.daysUntilMandatoryMaturity <= 0
                        ? "3년 의무기간 달성"
                        : `3년 만기 D-${formatNumber(isa.daysUntilMandatoryMaturity)}`}
                    </span>
                  ) : null}
                </div>

                {/* Tax-Free Allowance Gauge */}
                <div className="grid gap-1.5 rounded-lg border border-white/[0.08] bg-surface-950/60 p-3 text-xs">
                  <div className="flex items-baseline justify-between gap-2">
                    <span className="text-zinc-300">비과세 한도 사용 현황</span>
                    <span className="font-mono font-semibold tabular-nums text-zinc-100">
                      {money(isa.netTaxableProfitKrw)} / {money(isa.taxFreeLimitKrw)}
                    </span>
                  </div>
                  <div className="h-2 overflow-hidden rounded-full bg-white/[0.07]" aria-hidden="true">
                    <div
                      className="h-full rounded-full bg-gradient-to-r from-emerald-300 to-cyan-300 transition-all"
                      style={{ width: `${clampPct(isa.netTaxableProfitKrw, isa.taxFreeLimitKrw)}%` }}
                    />
                  </div>
                  <div className="flex flex-wrap items-center justify-between gap-2 text-[11px] text-zinc-400">
                    <span>남은 비과세 한도 {money(isa.remainingTaxFreeKrw)}</span>
                    <span className="font-medium text-emerald-200">
                      추정 절세액 {money(isa.estimatedTaxSavedKrw)}
                    </span>
                  </div>
                  <div className="mt-1 grid grid-cols-2 gap-2 border-t border-white/[0.06] pt-2 text-[11px] text-zinc-400">
                    <span>배당·이자 합계: <strong className="font-mono text-zinc-200">{money(isa.taxableDividendInterestKrw)}</strong></span>
                    <span>기타 ETF 실현손익: <strong className={cn("font-mono", profitClassName(isa.taxableEtfRealizedKrw))}>{money(isa.taxableEtfRealizedKrw)}</strong></span>
                  </div>
                </div>

                {/* Annual & Total Contribution Caps */}
                <div className="grid gap-2.5 text-xs">
                  <div className="grid gap-1">
                    <div className="flex items-center justify-between text-[11px]">
                      <span className="text-zinc-400">{year}년 신규 납입한도 (연 2,000만)</span>
                      <span className="font-mono tabular-nums text-zinc-200">
                        {money(isa.annualContributionKrw)} / {money(isa.annualContributionLimitKrw)}
                      </span>
                    </div>
                    <div className="h-1.5 overflow-hidden rounded-full bg-white/[0.07]" aria-hidden="true">
                      <div
                        className="h-full rounded-full bg-cyan-300/80"
                        style={{ width: `${clampPct(isa.annualContributionKrw, isa.annualContributionLimitKrw)}%` }}
                      />
                    </div>
                  </div>
                  <div className="grid gap-1">
                    <div className="flex items-center justify-between text-[11px]">
                      <span className="text-zinc-400">총 누적 납입한도 (최대 1억)</span>
                      <span className="font-mono tabular-nums text-zinc-200">
                        {money(isa.totalContributionKrw)} / {money(isa.totalContributionLimitKrw)}
                      </span>
                    </div>
                    <div className="h-1.5 overflow-hidden rounded-full bg-white/[0.07]" aria-hidden="true">
                      <div
                        className="h-full rounded-full bg-violet-300/80"
                        style={{ width: `${clampPct(isa.totalContributionKrw, isa.totalContributionLimitKrw)}%` }}
                      />
                    </div>
                  </div>
                </div>

                <p className="text-[11px] leading-relaxed text-zinc-500">
                  {isa.openedAt
                    ? `개설일 ${isa.openedAt} · 3년 의무만기 ${isa.mandatoryMaturityDate}. `
                    : "설정 > 계좌 관리에서 ISA 개설일과 세제 유형(일반형/서민형)을 입력하면 3년 만기와 한도가 자동 반영됩니다. "}
                  국내주식·국내주식형 ETF 매매차익은 비과세 대상이라 통산에서 제외되며, 세금 추정치는 참고용입니다.
                </p>
              </div>
            ) : null}
          </div>
        ) : null}
      </div>
    </Panel>
  );
}
