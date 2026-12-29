import { useState } from "react";
import { usePortfolioResource } from "../../hooks/usePortfolioResource";
import { portfolioApi } from "../../services/portfolioApi";
import { cn } from "../../utils/cn";
import { EmptyState, FormMessage, Panel } from "./fields";
import { byDate, daysLeft, eventDates, eventStatus, sourceText } from "./stockEvents";

const loadOverview = () => portfolioApi.getStockEventOverview();
const FIRST = 5;

/** What is coming for all followed stocks. Hidden while there is nothing to show. */
export function UpcomingEvents({ onSelectInstrument }: { onSelectInstrument: (instrumentId: number) => void }) {
  const { data, error } = usePortfolioResource(loadOverview, 60_000);
  const [showAll, setShowAll] = useState(false);
  if (!data) return error ? <FormMessage error={`일정을 불러오지 못했습니다. ${error}`} /> : null;
  const events = [...data.events].sort(byDate);
  if (events.length === 0) return null;

  return (
    <Panel title="📅 다가오는 일정" description="보유·관심 종목의 앞으로 90일입니다. 미국 종목은 미국 날짜입니다.">
      <ul className="divide-y divide-white/5">
        {(showAll ? events : events.slice(0, FIRST)).map((event) => {
          const left = daysLeft(event);
          return (
            <li key={event.id}>
              <button
                type="button"
                onClick={() => onSelectInstrument(event.instrumentId)}
                className="flex min-h-11 w-full flex-wrap items-baseline gap-x-3 gap-y-1 py-2.5 text-left text-sm transition hover:bg-white/[0.03]"
              >
                <span className="w-16 shrink-0 font-mono text-xs text-amber-200">{left ?? eventStatus[event.status].text}</span>
                <span className="min-w-0 flex-1 text-zinc-100 [overflow-wrap:anywhere]">
                  {event.stockName} · {event.title}
                </span>
                <span className="flex w-full items-baseline gap-2 pl-[4.75rem] font-mono text-xs tabular-nums text-zinc-400 sm:w-auto sm:pl-0">
                  {event.dateFrom ? eventDates(event) : null}
                  {left ? (
                    <span className={cn("rounded border px-1.5 py-0.5 font-sans text-[11px]", eventStatus[event.status].className)}>
                      {eventStatus[event.status].text}
                    </span>
                  ) : null}
                </span>
              </button>
            </li>
          );
        })}
      </ul>
      {events.length > FIRST ? (
        <button type="button" onClick={() => setShowAll((value) => !value)} className="mt-2 min-h-9 text-xs text-zinc-400 hover:text-zinc-100">
          {showAll ? "접기" : `나머지 ${events.length - FIRST}건 보기`}
        </button>
      ) : null}
    </Panel>
  );
}

/** Tells "no events" apart from "could not be checked". */
export function EventSourcesPanel() {
  const { data, error } = usePortfolioResource(loadOverview);
  return (
    <Panel title="종목 일정 수집 상태" description="공시는 10분마다, 실적일과 배당은 매일 06:30에 확인합니다.">
      <FormMessage error={error} />
      {data?.stocks.length ? (
        <ul className="divide-y divide-white/5">
          {data.stocks.map((stock) => (
            <li key={stock.instrumentId} className="grid gap-1 py-3 text-xs text-zinc-400 sm:grid-cols-[10rem_1fr]">
              <span className="text-sm text-zinc-100">{stock.stockName}</span>
              <span className="grid gap-1">
                {stock.sources.map((source) => (
                  <span key={source.name}>
                    {source.name} {sourceText(source)}
                  </span>
                ))}
              </span>
            </li>
          ))}
        </ul>
      ) : data ? (
        <EmptyState>보유하거나 관심 등록한 종목이 없습니다.</EmptyState>
      ) : null}
    </Panel>
  );
}
