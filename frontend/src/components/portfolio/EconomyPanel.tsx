import { usePortfolioResource } from "../../hooks/usePortfolioResource";
import { portfolioApi, type EconomyIndicator } from "../../services/portfolioApi";
import { FormMessage, Panel } from "./fields";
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

/** US rates, prices and jobs, with AI comments. The FRED figures (PCE, VIX) never get one: its terms forbid it. */
export function EconomyPanel() {
  const { data, error, loading } = usePortfolioResource(loadEconomy);
  const comment = usePortfolioResource(loadComment);
  const comments = new Map(comment.data?.comments.map((item) => [item.label, item.comment]));

  return (
    <Panel title="미국 경제 지표" description="금리·물가·고용입니다. 주식 시장 전체에 영향을 주는 숫자입니다.">
      <FormMessage error={error} />
      {!data && loading ? <div className="h-40 animate-pulse rounded-xl bg-white/[0.04]" /> : null}
      {data ? (
        <div className="grid gap-4">
          <div className="rounded-xl border border-emerald-300/20 bg-emerald-300/[0.05] p-3.5" aria-live="polite">
            <h3 className="text-xs font-semibold text-emerald-200">주식 시장에 부담일까, 도움일까? (AI 분석)</h3>
            {comment.data ? (
              <>
                <p className="mt-1.5 text-sm leading-relaxed text-zinc-100 [overflow-wrap:anywhere]">{comment.data.summary}</p>
                <p className="mt-1.5 text-[11px] text-zinc-400">{AI_NOTE}</p>
              </>
            ) : comment.loading ? (
              <p className="mt-1.5 text-sm text-zinc-400">AI가 숫자를 분석하는 중…</p>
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
              <div key={item.name} className="rounded-xl border border-white/[0.08] bg-white/[0.02] p-3">
                <dt className="text-xs text-zinc-400">{item.name}</dt>
                <dd className="mt-1">
                  {item.value == null ? (
                    <p className="text-xs text-amber-200">불러오지 못했습니다</p>
                  ) : (
                    <p className="flex flex-wrap items-baseline gap-x-2 tabular-nums">
                      <span className="font-mono text-base font-semibold text-zinc-100">{figure(item.value, item.unit)}</span>
                      <span className="text-xs text-zinc-400">{context(item)}</span>
                    </p>
                  )}
                  <details className="group mt-1 text-xs text-zinc-400">
                    <summary className="flex min-h-9 cursor-pointer list-none items-center [&::-webkit-details-marker]:hidden">
                      무슨 뜻인가요? <span aria-hidden="true" className="ml-1 transition group-open:rotate-180">▾</span>
                    </summary>
                    <p className="pb-1 leading-relaxed text-zinc-300">{item.meaning}</p>
                  </details>
                  {comments.get(item.name) ? (
                    <p className="mt-2 border-t border-white/[0.06] pt-2 text-[13px] leading-relaxed text-zinc-100 [overflow-wrap:anywhere]">
                      💬 {comments.get(item.name)}
                    </p>
                  ) : null}
                </dd>
              </div>
            ))}
          </dl>
          {data.releases.length > 0 ? (
            <div className="text-xs text-zinc-400">
              <h3 className="mb-1.5 font-medium text-zinc-300">다음 발표 (미국 날짜)</h3>
              <ul className="flex flex-wrap gap-x-5 gap-y-1">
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
            출처: 뉴욕 연방준비은행, 미국 재무부, 미국 노동통계국. PCE·VIX(Cboe)·발표 날짜는 FRED이며, FRED 약관에 따라 AI 분석을 붙이지
            않습니다. This product uses the FRED® API but is not endorsed or certified by the Federal Reserve Bank of St. Louis.{" "}
            <a href="https://fred.stlouisfed.org/docs/api/terms_of_use.html" target="_blank" rel="noreferrer" className="underline hover:text-zinc-100">
              이용약관
            </a>
          </p>
        </div>
      ) : null}
    </Panel>
  );
}
