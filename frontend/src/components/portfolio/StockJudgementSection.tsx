import { useState } from "react";
import { usePortfolioErrorHandler } from "../../hooks/usePortfolioResource";
import { portfolioApi, type ReportFact, type StockJudgement } from "../../services/portfolioApi";
import { cn } from "../../utils/cn";
import { FactRows } from "./FactRows";
import { ActionButton, FormMessage } from "./fields";

export const AI_NOTE = "AI가 이 숫자들만 보고 쓴 의견입니다. 틀릴 수 있고, 사거나 팔라는 뜻이 아닙니다.";

const LEVEL_COLORS: Record<string, string> = {
  "싼 편": "border-emerald-300/40 text-emerald-200",
  낮음: "border-emerald-300/40 text-emerald-200",
  "비싼 편": "border-amber-300/40 text-amber-200",
  높음: "border-amber-300/40 text-amber-200",
};

function Verdict({ title, level, reasons }: { title: string; level: string; reasons: string[] }) {
  return (
    <div className="rounded-md border border-white/10 bg-white/[0.02] p-3">
      <p className="flex items-center justify-between gap-2 text-xs text-zinc-400">
        {title}
        <span className={cn("rounded-full border px-2.5 py-0.5 text-sm font-semibold", LEVEL_COLORS[level] ?? "border-white/20 text-zinc-100")}>{level}</span>
      </p>
      <ul className="mt-2 grid list-disc gap-1 pl-4 text-[13px] leading-relaxed text-zinc-200 [overflow-wrap:anywhere]">
        {reasons.map((reason) => (
          <li key={reason}>{reason}</li>
        ))}
      </ul>
    </div>
  );
}

/** Is the price reasonable, and how risky is it? Asked for by a button, because each answer is an AI call. */
export function StockJudgementSection({ instrumentId, facts }: { instrumentId: number; facts: ReportFact[] }) {
  const handleError = usePortfolioErrorHandler();
  const [data, setData] = useState<StockJudgement | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);

  async function load() {
    setLoading(true);
    setError(null);
    try {
      setData(await portfolioApi.getInstrumentJudgement(instrumentId));
    } catch (caught) {
      setError(handleError(caught));
    } finally {
      setLoading(false);
    }
  }

  return (
    <>
      <section className="rounded-lg border border-white/10 p-4" aria-live="polite">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <h3 className="text-sm font-medium text-zinc-100">지금 가격, 적절할까요?</h3>
          {data ? null : (
            <ActionButton disabled={loading} onClick={() => void load()}>
              {loading ? "AI가 분석하는 중…" : "AI 분석 보기"}
            </ActionButton>
          )}
        </div>
        <FormMessage error={error} />
        {data ? (
          <div className="mt-3 grid gap-3">
            <p className="text-sm leading-relaxed text-zinc-100 [overflow-wrap:anywhere]">{data.summary}</p>
            <div className="grid gap-2.5 sm:grid-cols-2">
              <Verdict title="가격 수준" level={data.priceLevel} reasons={data.priceReasons} />
              <Verdict title="위험도" level={data.riskLevel} reasons={data.riskReasons} />
            </div>
            {data.watch ? (
              <p className="text-[13px] leading-relaxed text-zinc-300 [overflow-wrap:anywhere]">
                <span className="font-medium text-zinc-100">지켜볼 것: </span>
                {data.watch}
              </p>
            ) : null}
            <p className="text-[11px] leading-relaxed text-zinc-400">
              {new Date(data.writtenAt).toLocaleString("ko-KR", { timeZone: "Asia/Seoul", month: "numeric", day: "numeric", hour: "2-digit", minute: "2-digit" })}{" "}
              숫자 기준. 업종 평균과 이익 성장률은 아직 없어서 빠져 있습니다. {AI_NOTE}
            </p>
          </div>
        ) : null}
      </section>
      {facts.length > 0 ? (
        <section className="rounded-lg border border-white/10 p-4">
          <h3 className="mb-1 text-sm font-medium text-zinc-100">
            숫자와 뜻 <span className="text-xs font-normal text-zinc-400">누르면 뜻이 펼쳐집니다</span>
          </h3>
          <FactRows facts={[...facts, ...(data?.longRun ?? [])]} />
        </section>
      ) : null}
    </>
  );
}
