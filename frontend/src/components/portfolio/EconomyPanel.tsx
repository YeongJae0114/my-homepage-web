import { useState } from "react";
import { usePortfolioResource } from "../../hooks/usePortfolioResource";
import { portfolioApi, type EconomyIndicator, type EconomyResponse } from "../../services/portfolioApi";
import { cn } from "../../utils/cn";
import { TrendChart } from "./charts";
import { QuestionMark } from "./FactRows";
import { FormMessage } from "./fields";
import { AI_NOTE } from "./StockJudgementSection";

const loadEconomy = () => portfolioApi.getEconomy();
const loadComment = () => portfolioApi.getEconomyComment();

function figure(value: number, unit: string) {
  if (unit === "천 명") return `${(value * 1000).toLocaleString("ko-KR")}명`;
  return `${value.toLocaleString("ko-KR", { maximumFractionDigits: 2 })}${unit}`;
}

function context({ previous, yearAgo, unit, date, monthly }: EconomyIndicator) {
  const [, month, day] = (date ?? "").split("-").map(Number);
  return [
    previous == null ? null : `직전 ${figure(previous, unit)}`,
    yearAgo == null ? null : `1년 전 ${figure(yearAgo, unit)}`,
    monthly ? `${month}월 수치` : `${month}/${day} 기준`,
  ]
    .filter(Boolean)
    .join(" · ");
}

/** Shown at the top of the strip, found by how the server's name starts. */
const HEADLINES = [
  { label: "미국 기준금리", name: "기준금리" },
  { label: "10년물 금리", name: "국채 10년물" },
  { label: "소비자물가", name: "소비자물가" },
];

/** Korean date and hour. The announcement comes at 03:00 or 04:00 in Seoul. */
function decisionTime(instant: string) {
  const seoul = new Date(Date.parse(instant) + 9 * 60 * 60 * 1000);
  return { day: `${seoul.getUTCMonth() + 1}/${seoul.getUTCDate()}`, hour: `새벽 ${seoul.getUTCHours()}시` };
}

/** One line of US rates and prices that opens to all figures. */
export function EconomyPanel() {
  const { data, error, loading } = usePortfolioResource(loadEconomy);
  const [open, setOpen] = useState(false);

  if (!data) {
    return loading ? <div className="h-16 animate-pulse rounded-xl bg-white/[0.04]" /> : <FormMessage error={error} />;
  }
  const headlines = HEADLINES.map(({ label, name }) => {
    const item = data.indicators.find((indicator) => indicator.name.startsWith(name));
    return { label, value: item?.value == null ? "–" : figure(item.value, item.unit) };
  });
  const decision = data.nextRateDecision ? decisionTime(data.nextRateDecision).day : "–";

  return (
    <section aria-label="미국 금리와 물가" className="rounded-xl border border-white/[0.08] bg-white/[0.02]">
      <button
        type="button"
        aria-expanded={open}
        onClick={() => setOpen(!open)}
        className="flex w-full items-center gap-2 rounded-xl px-3.5 py-3 text-left transition hover:bg-white/[0.03] sm:px-4"
      >
        <span className="grid min-w-0 flex-1 grid-cols-4 gap-x-2">
          {[...headlines, { label: "금리 결정", value: decision }].map(({ label, value }) => (
            <span key={label} className="min-w-0">
              <span className="block text-[11px] leading-tight text-zinc-400">{label}</span>
              <span className="mt-0.5 block font-mono text-sm font-semibold tabular-nums text-zinc-100">{value}</span>
            </span>
          ))}
        </span>
        <span aria-hidden="true" className={cn("shrink-0 text-zinc-400 transition-transform", open && "rotate-90")}>
          ›
        </span>
      </button>
      {open ? (
        <div className="border-t border-white/[0.06] p-3.5 sm:p-4">
          <EconomyDetail data={data} />
        </div>
      ) : null}
    </section>
  );
}

/** The meaning and the past year stay folded; the chart is only drawn once there is room for it. */
function IndicatorCard({ item, comment }: { item: EconomyIndicator; comment?: string }) {
  const [open, setOpen] = useState(false);
  return (
    <div className="rounded-xl border border-white/[0.08] bg-white/[0.02] p-3">
      <dt className="text-xs text-zinc-400">
        <details className="group" onToggle={(event) => setOpen(event.currentTarget.open)}>
          <summary className="flex min-h-9 cursor-pointer list-none items-center [&::-webkit-details-marker]:hidden">
            {item.name}
            <QuestionMark />
          </summary>
          <p className="pb-1.5 leading-relaxed text-zinc-300">{item.meaning}</p>
          {open && item.history?.length > 1 ? (
            <TrendChart
              points={item.history}
              label={item.name}
              format={(value) => figure(value, item.unit)}
              steps={item.name.startsWith("기준금리")}
            />
          ) : null}
        </details>
      </dt>
      <dd>
        {item.value == null ? (
          <p className="text-xs text-amber-200">불러오지 못했습니다</p>
        ) : (
          <p className="flex flex-wrap items-baseline gap-x-2 tabular-nums">
            <span className="font-mono text-base font-semibold text-zinc-100">{figure(item.value, item.unit)}</span>
            <span className="text-xs text-zinc-400">{context(item)}</span>
          </p>
        )}
        {comment ? (
          <p className="mt-2 border-t border-white/[0.06] pt-2 text-[13px] leading-relaxed text-zinc-100 [overflow-wrap:anywhere]">💬 {comment}</p>
        ) : null}
      </dd>
    </div>
  );
}

/** Rates, prices and jobs, with AI comments. The FRED figures (PCE, VIX) never get one: its terms forbid it. */
function EconomyDetail({ data }: { data: EconomyResponse }) {
  const comment = usePortfolioResource(loadComment);
  const decision = data.nextRateDecision ? decisionTime(data.nextRateDecision) : null;
  const comments = new Map(comment.data?.comments.map((item) => [item.label, item.comment]));

  return (
    <div className="grid gap-4">
      <div className="rounded-xl border border-emerald-300/20 bg-emerald-300/[0.05] p-3.5" aria-live="polite">
        <h3 className="text-xs font-semibold text-emerald-200">AI 분석</h3>
        {comment.data ? (
          <>
            <p className="mt-1.5 text-sm leading-relaxed text-zinc-100 [overflow-wrap:anywhere]">{comment.data.summary}</p>
            <p className="mt-1.5 text-[11px] text-zinc-400">{AI_NOTE}</p>
          </>
        ) : comment.loading ? (
          <p className="mt-1.5 text-sm text-zinc-400">분석 중…</p>
        ) : (
          <p className="mt-1.5 text-sm text-zinc-400">
            {comment.error}{" "}
            <button type="button" onClick={() => void comment.reload()} className="min-h-9 text-zinc-200 underline hover:text-white">
              다시 시도
            </button>
          </p>
        )}
      </div>
      <dl className="grid gap-2.5 sm:grid-cols-2 lg:grid-cols-3">
        {data.indicators.map((item) => (
          <IndicatorCard key={item.name} item={item} comment={comments.get(item.name)} />
        ))}
      </dl>
      {data.releases.length > 0 || decision ? (
        <div className="text-xs text-zinc-400">
          <h3 className="mb-1.5 font-medium text-zinc-300">다음 발표 (미국 날짜)</h3>
          <ul className="flex flex-wrap gap-x-5 gap-y-1">
            {decision ? (
              <li>
                금리 결정{" "}
                <span className="font-mono text-zinc-200">
                  {decision.day} {decision.hour}
                </span>{" "}
                (한국 시간)
              </li>
            ) : null}
            {data.releases.map((release) => (
              <li key={release.name}>
                {release.name}{" "}
                <span className="font-mono text-zinc-200">{release.date.slice(5).split("-").map(Number).join("/")}</span>
              </li>
            ))}
          </ul>
        </div>
      ) : null}
      <p className="text-[11px] leading-relaxed text-zinc-400">
        출처: 미국 연방준비제도, 뉴욕 연방준비은행, 미국 재무부, 미국 노동통계국. PCE·VIX(Cboe)·발표 날짜는 FRED이며, FRED 약관에 따라 AI 분석을 붙이지
        않습니다. This product uses the FRED® API but is not endorsed or certified by the Federal Reserve Bank of St. Louis.{" "}
        <a href="https://fred.stlouisfed.org/docs/api/terms_of_use.html" target="_blank" rel="noreferrer" className="underline hover:text-zinc-100">
          이용약관
        </a>
      </p>
    </div>
  );
}
