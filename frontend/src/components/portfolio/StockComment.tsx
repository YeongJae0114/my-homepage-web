import { useState } from "react";
import { usePortfolioErrorHandler } from "../../hooks/usePortfolioResource";
import { portfolioApi, type Commentary } from "../../services/portfolioApi";
import { ActionButton, FormMessage } from "./fields";

export const AI_NOTE = "AI가 숫자를 풀어 쓴 설명입니다. 틀릴 수 있고, 사거나 팔라는 뜻이 아닙니다.";

/** The stock's figures in plain words. Written when asked for, because each one is an AI call. */
export function StockComment({ instrumentId }: { instrumentId: number }) {
  const handleError = usePortfolioErrorHandler();
  const [data, setData] = useState<Commentary | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);

  async function load() {
    setLoading(true);
    setError(null);
    try {
      setData(await portfolioApi.getInstrumentComment(instrumentId));
    } catch (caught) {
      setError(handleError(caught));
    } finally {
      setLoading(false);
    }
  }

  return (
    <section className="rounded-lg border border-white/10 p-4" aria-live="polite">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 className="text-sm font-medium text-zinc-100">이 숫자들, 무슨 뜻일까요?</h3>
        {data ? null : (
          <ActionButton disabled={loading} onClick={() => void load()}>
            {loading ? "AI가 풀어 쓰는 중…" : "AI로 쉽게 설명 보기"}
          </ActionButton>
        )}
      </div>
      <FormMessage error={error} />
      {data ? (
        <div className="mt-3 grid gap-3">
          <p className="text-sm leading-relaxed text-zinc-100 [overflow-wrap:anywhere]">{data.summary}</p>
          <dl className="divide-y divide-white/5">
            {data.comments.map((item) => (
              <div key={item.label} className="grid gap-1 py-2.5">
                <dt className="flex flex-wrap items-baseline justify-between gap-x-3 gap-y-0.5 text-xs text-zinc-400">
                  <span>{item.label}</span>
                  <span className="font-mono tabular-nums text-zinc-200">{item.value}</span>
                </dt>
                {item.comment ? <dd className="text-sm leading-relaxed text-zinc-300 [overflow-wrap:anywhere]">{item.comment}</dd> : null}
              </div>
            ))}
          </dl>
          <p className="text-[11px] text-zinc-400">
            {new Date(data.writtenAt).toLocaleString("ko-KR", { timeZone: "Asia/Seoul", month: "numeric", day: "numeric", hour: "2-digit", minute: "2-digit" })}{" "}
            숫자 기준. {AI_NOTE}
          </p>
        </div>
      ) : null}
    </section>
  );
}
