import { useId, useState, type KeyboardEvent, type ReactNode } from "react";
import type {
  BriefingSide,
  OpinionResult,
  ReportGroup,
  ReportSection,
  ReportSource,
  ReportType,
  StructuredReportContent,
} from "../../services/portfolioApi";
import { cn } from "../../utils/cn";
import { formatPercent } from "./labels";

type ReportProps = {
  content: StructuredReportContent;
  reportType: ReportType;
  onOpenCoach?: (prompt?: string) => void;
};

type ReportTab = {
  id: string;
  group: ReportGroup;
  label: string;
  hasContent: (content: StructuredReportContent) => boolean;
  render: (props: ReportProps) => ReactNode;
};

const reportGroups: { id: ReportGroup; label: string }[] = [
  { id: "MARKET", label: "🌐 시장 조사" },
  { id: "MINE", label: "💼 내 주식" },
];

/**
 * Tabs with a layout of their own. Topics the server fills in (content.sections) need no entry here:
 * each one is shown as a tab after these, in its group.
 */
const reportTabs: ReportTab[] = [
  { id: "summary", group: "MARKET", label: "요약", hasContent: () => true, render: (props) => <MarketSummaryTab {...props} /> },
  {
    id: "market",
    group: "MARKET",
    label: "호재·악재",
    hasContent: (c) => !!c.directionalBriefings || c.riskAlerts.length > 0 || !!c.marketSpotlights?.length,
    render: (props) => <MarketTab {...props} />,
  },
  {
    id: "my-summary",
    group: "MINE",
    label: "요약",
    hasContent: (c) => !!c.mySummary || c.actionChecklist.length > 0 || !!c.marketSpotlights?.some((spot) => spot.relationToMe),
    render: (props) => <MySummaryTab {...props} />,
  },
  {
    id: "stocks",
    group: "MINE",
    label: "종목 진단",
    hasContent: (c) => c.holdingAnalyses.length > 0 || !!c.watchlistSignals?.length || !!c.opinionResults?.length,
    render: (props) => <StocksTab {...props} />,
  },
];

export function ReportTabs(props: ReportProps) {
  const { content } = props;
  const baseId = useId();
  const [selectedGroup, setSelectedGroup] = useState<ReportGroup>("MARKET");
  const [selectedId, setSelectedId] = useState(reportTabs[0].id);
  const allTabs = [
    ...reportTabs
      .filter((tab) => tab.hasContent(content))
      .map((tab) => ({ id: tab.id, group: tab.group, label: tab.label, render: () => tab.render(props) })),
    ...(content.sections ?? []).map((section) => ({
      id: section.id,
      group: section.group ?? "MINE",
      label: section.title,
      render: () => <SectionTab section={section} />,
    })),
  ];
  const groups = reportGroups.filter((group) => allTabs.some((tab) => tab.group === group.id));
  const activeGroup = groups.find((group) => group.id === selectedGroup) ?? groups[0];
  const tabs = allTabs.filter((tab) => tab.group === activeGroup.id);
  // The choice stays while moving between reports; a report without that tab shows its first one.
  const active = tabs.find((tab) => tab.id === selectedId) ?? tabs[0];

  function onKeyDown(event: KeyboardEvent<HTMLDivElement>) {
    const step = event.key === "ArrowRight" ? 1 : event.key === "ArrowLeft" ? -1 : 0;
    if (!step) return;
    event.preventDefault();
    const next = (tabs.indexOf(active) + step + tabs.length) % tabs.length;
    setSelectedId(tabs[next].id);
    (event.currentTarget.children[next] as HTMLElement).focus();
  }

  return (
    <div className="grid min-w-0 gap-4">
      <div role="group" aria-label="리포트 구분" className="grid grid-cols-2 gap-1 rounded-lg border border-white/10 bg-white/[0.02] p-1">
        {groups.map((group) => (
          <button
            key={group.id}
            type="button"
            aria-pressed={group === activeGroup}
            onClick={() => setSelectedGroup(group.id)}
            className={cn(
              "min-h-11 rounded-md px-3 text-sm font-semibold transition",
              group === activeGroup ? "bg-white/10 text-zinc-50" : "text-zinc-400 hover:text-zinc-100",
            )}
          >
            {group.label}
          </button>
        ))}
      </div>
      <div role="tablist" aria-label={`${activeGroup.label} 주제`} onKeyDown={onKeyDown} className="flex min-w-0 overflow-x-auto border-b border-white/10 [scrollbar-width:none]">
        {tabs.map((tab) => (
          <button
            key={tab.id}
            type="button"
            role="tab"
            id={`${baseId}-${tab.id}`}
            aria-selected={tab === active}
            aria-controls={`${baseId}-panel`}
            tabIndex={tab === active ? 0 : -1}
            onClick={() => setSelectedId(tab.id)}
            className={cn(
              "min-h-11 shrink-0 whitespace-nowrap border-b-2 px-3.5 text-sm font-medium transition",
              tab === active ? "border-emerald-300 text-emerald-100" : "border-transparent text-zinc-400 hover:text-zinc-100",
            )}
          >
            {tab.label}
          </button>
        ))}
      </div>
      <div role="tabpanel" id={`${baseId}-panel`} aria-labelledby={`${baseId}-${active.id}`} className="grid min-w-0 gap-5">
        {active.render()}
      </div>
      {content.removedCount ? (
        <p className="text-xs text-zinc-500">근거나 수치가 원본 자료와 맞지 않는 내용 {content.removedCount}곳을 뺐습니다.</p>
      ) : null}
    </div>
  );
}

function MarketSummaryTab({ content }: ReportProps) {
  return (
    <>
      <p className="text-sm leading-relaxed text-zinc-200">{content.overallSummary}</p>

      {content.finalEasySummary ? (
        <div className="rounded-lg border border-cyan-300/25 bg-cyan-300/[0.06] p-3.5">
          <h4 className="text-xs font-semibold text-cyan-200">📝 마지막 핵심 정리 (쉬운 3줄 요약)</h4>
          <p className="mt-1.5 whitespace-pre-line text-xs leading-relaxed text-zinc-100">
            {content.finalEasySummary}
          </p>
        </div>
      ) : null}

      {content.marketContext ? (
        <p className="rounded-md border border-white/10 bg-white/[0.03] px-3.5 py-2.5 text-xs text-zinc-300">
          <span className="font-semibold text-zinc-100">시장 흐름: </span>
          {content.marketContext}
        </p>
      ) : null}

      {content.ongoingContextSummary ? (
        <div className="rounded-lg border border-white/10 bg-white/[0.03] p-3.5">
          <h4 className="text-xs font-semibold text-zinc-200">📌 이미 알고 있는 기존 흐름 정리</h4>
          <p className="mt-1.5 text-xs leading-relaxed text-zinc-300">{content.ongoingContextSummary}</p>
        </div>
      ) : null}
    </>
  );
}

function MySummaryTab({ content, reportType }: ReportProps) {
  const related = content.marketSpotlights?.filter((spot) => spot.relationToMe) ?? [];
  return (
    <>
      {content.mySummary ? (
        <p className="whitespace-pre-line text-sm leading-relaxed text-zinc-200">{content.mySummary}</p>
      ) : null}

      {content.actionChecklist.length > 0 ? (
        <div className="rounded-md border border-emerald-300/20 bg-emerald-300/[0.04] p-3.5">
          <h4 className="text-xs font-semibold text-emerald-200">
            {reportType === "MORNING_BRIEF" ? "☕ 출근길 코치의 한마디" : "🧭 코치의 추천 액션"}
          </h4>
          <ul className="mt-2 grid gap-1.5 text-xs text-zinc-200">
            {content.actionChecklist.map((item, idx) => (
              <li key={idx}>• {item}</li>
            ))}
          </ul>
        </div>
      ) : null}

      {related.length > 0 ? (
        <div className="rounded-lg border border-white/10 bg-white/[0.03] p-3.5">
          <h4 className="text-xs font-semibold text-zinc-200">🔗 시장 주목주와 내 계좌</h4>
          <ul className="mt-1.5 grid gap-1.5 text-xs leading-relaxed text-zinc-300">
            {related.map((spot) => (
              <li key={spot.symbol}>
                <strong className="font-medium text-zinc-100">{spot.name}</strong> · {spot.relationToMe}
              </li>
            ))}
          </ul>
        </div>
      ) : null}
    </>
  );
}

function MarketTab({ content, reportType, onOpenCoach }: ReportProps) {
  return (
    <>
      {content.directionalBriefings ? (
        <div className="min-w-0 space-y-2">
          <p className="text-xs text-zinc-400">
            거래일 {content.directionalBriefings.tradingDate}
            {(content.directionalBriefings.bullish.errorMessage || content.directionalBriefings.bearish.errorMessage)
              && " · 일부 생성 실패"}
          </p>
          <div className="grid min-w-0 gap-3 sm:grid-cols-2">
            <DirectionCard bullish side={content.directionalBriefings.bullish} />
            <DirectionCard bullish={false} side={content.directionalBriefings.bearish} />
          </div>
        </div>
      ) : content.riskAlerts.length > 0 ? (() => {
        const bullish = content.riskAlerts.filter((r) => !isBearishRiskAlert(r));
        const bearish = content.riskAlerts.filter((r) => isBearishRiskAlert(r));
        return (
          <div className="grid gap-3 sm:grid-cols-2">
            <div className="grid content-start gap-2">
              <h4 className="text-xs font-semibold text-emerald-200">
                {reportType === "MORNING_BRIEF" ? "📈 간밤 미국 호재 · 상승 동력" : "📈 오늘의 호재 · 상승 동력"}
              </h4>
              {bullish.length === 0 ? (
                <p className="rounded-md border border-white/10 bg-white/[0.02] p-3 text-xs text-zinc-500">
                  뚜렷한 신규 호재 소식이 없습니다.
                </p>
              ) : (
                bullish.map((item, idx) => (
                  <div key={`bull-${idx}`} className="rounded-md border border-emerald-300/25 bg-emerald-300/[0.06] p-3 text-xs text-emerald-100">
                    <p className="font-semibold">📈 {item.title}</p>
                    <p className="mt-1 text-zinc-200/90">{item.detail}</p>
                    <SourceList sources={item.sources} />
                  </div>
                ))
              )}
            </div>

            <div className="grid content-start gap-2">
              <h4 className="text-xs font-semibold text-rose-200">
                {reportType === "MORNING_BRIEF" ? "🚨 간밤 미국 악재 · 경계 리스크" : "🚨 오늘의 악재 · 경계 리스크"}
              </h4>
              {bearish.length === 0 ? (
                <p className="rounded-md border border-white/10 bg-white/[0.02] p-3 text-xs text-zinc-500">
                  뚜렷한 신규 악재·경고 소식이 없습니다.
                </p>
              ) : (
                bearish.map((item, idx) => (
                  <div key={`bear-${idx}`} className="rounded-md border border-rose-300/30 bg-rose-400/10 p-3 text-xs text-rose-100">
                    <p className="font-semibold">🚨 {item.title}</p>
                    <p className="mt-1 text-rose-100/90">{item.detail}</p>
                    <SourceList sources={item.sources} />
                  </div>
                ))
              )}
            </div>
          </div>
        );
      })() : null}

      {(content.marketSpotlights?.length ?? 0) > 0 ? (
        <div className="grid gap-2">
          <h4 className="text-xs font-semibold uppercase tracking-wider text-zinc-400">
            🔥 비보유 시장 주목주 (섹터·거래대금·뉴스 기반 호재 & 악재)
          </h4>
          <div className="grid gap-2.5 sm:grid-cols-2">
            {content.marketSpotlights!.map((spot, idx) => {
              const isBear = !!spot.sentiment && spot.sentiment.toUpperCase().includes("BEAR");
              return (
                <div
                  key={`spot-${idx}`}
                  className={cn(
                    "rounded-lg border p-3.5 text-xs",
                    isBear
                      ? "border-sky-300/25 bg-sky-400/[0.06]"
                      : "border-rose-300/25 bg-rose-400/[0.06]",
                  )}
                >
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div className="min-w-0">
                      <span className="font-semibold text-zinc-100">{spot.name}</span>{" "}
                      <span className="font-mono text-[11px] text-zinc-400">{spot.symbol}</span>
                      {spot.sector ? (
                        <span className="ml-1.5 rounded bg-white/[0.06] px-1.5 py-0.5 text-[10px] text-zinc-300">
                          {spot.sector}
                        </span>
                      ) : null}
                    </div>
                    <span
                      className={cn(
                        "rounded px-2 py-0.5 text-[11px] font-medium",
                        isBear ? "bg-sky-400/15 text-sky-200" : "bg-rose-400/15 text-rose-200",
                      )}
                    >
                      {isBear ? "🚨 악재·주의" : "📈 호재·강세"}
                      {spot.changeSummary ? ` · ${spot.changeSummary}` : ""}
                    </span>
                  </div>
                  <p className="mt-2 leading-relaxed text-zinc-200">{spot.whyHot}</p>
                  <SourceList sources={spot.sources} />
                  {onOpenCoach ? (
                    <div className="mt-2 flex justify-end">
                      <button
                        type="button"
                        onClick={() =>
                          onOpenCoach(
                            `브리핑 주목주로 나온 ${spot.name}(${spot.symbol})의 호재와 악재를 더 자세히 비교해 주고, 내 현재 포트폴리오에 관심 종목으로 추가하거나 편입할 가치가 있는지 알려줘.`,
                          )
                        }
                        className="rounded bg-white/[0.07] px-2 py-0.5 text-[11px] text-emerald-200 hover:bg-emerald-300/20"
                      >
                        💬 코치에게 이 종목 묻기
                      </button>
                    </div>
                  ) : null}
                </div>
              );
            })}
          </div>
        </div>
      ) : null}
    </>
  );
}

function StocksTab({ content, reportType }: ReportProps) {
  return (
    <>
      {content.holdingAnalyses.length > 0 ? (
        <div className="grid gap-2">
          <h4 className="text-xs font-semibold uppercase tracking-wider text-zinc-400">
            {reportType === "MORNING_BRIEF" ? "🎯 내 보유 종목 개장 전 포인트" : "👀 보유 종목별 코치 진단"}
          </h4>
          <div className="grid gap-2.5 sm:grid-cols-2">
            {content.holdingAnalyses.map((item, idx) => (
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
                {item.watchPoint ? <p className="mt-1.5 text-xs text-zinc-400">포인트: {item.watchPoint}</p> : null}
              </div>
            ))}
          </div>
        </div>
      ) : null}

      {(content.watchlistSignals?.length ?? 0) > 0 ? (
        <div className="grid gap-2">
          <h4 className="text-xs font-semibold uppercase tracking-wider text-amber-200/90">
            👀 내 관심 종목 체크
          </h4>
          <div className="grid gap-2.5 sm:grid-cols-2">
            {content.watchlistSignals!.map((w, idx) => (
              <div key={`watch-${idx}`} className="rounded-md border border-amber-300/20 bg-amber-300/[0.04] p-3.5 text-xs">
                <div className="flex items-center justify-between gap-2">
                  <span className="font-medium text-zinc-100">
                    ⭐ {w.name} <span className="font-mono text-zinc-500">{w.symbol}</span>
                  </span>
                  <span className={cn("rounded border px-2 py-0.5 text-[11px] font-medium", stanceStyle(w.stance))}>
                    {w.stance}
                  </span>
                </div>
                <p className="mt-2 leading-relaxed text-zinc-200">{w.summary}</p>
                {w.actionNote ? <p className="mt-1 text-amber-200/80">메모 비교: {w.actionNote}</p> : null}
              </div>
            ))}
          </div>
        </div>
      ) : null}

      {content.opinionResults?.length ? <OpinionResults results={content.opinionResults} /> : null}
    </>
  );
}

/** Any topic the server sends as plain values. */
function SectionTab({ section }: { section: ReportSection }) {
  return (
    <ul className="grid gap-2.5 sm:grid-cols-2">
      {section.items.map((item) => (
        <li key={item.name} className="min-w-0 rounded-md border border-white/10 bg-surface-900/60 p-3.5">
          <h4 className="text-sm font-medium text-zinc-100">{item.name}</h4>
          <dl className="mt-2 grid gap-1.5 text-xs">
            {item.facts.map((fact) => (
              <div key={fact.label} className="flex justify-between gap-x-3">
                <dt className="shrink-0 text-zinc-400">{fact.label}</dt>
                <dd className="break-keep text-right tabular-nums text-zinc-100">{fact.value}</dd>
              </div>
            ))}
          </dl>
        </li>
      ))}
    </ul>
  );
}

const BEARISH_HINT_WORDS = [
  "하락", "급락", "약세", "우려", "경고", "쇼크", "적자", "하향", "순매도", "관세", "제재", "둔화", "위기", "부진", "악재", "차익실현", "폭락",
];

function isBearishRiskAlert(item: { severity: string; sentiment?: string | null; title: string; detail: string }): boolean {
  if (item.sentiment) {
    const upper = item.sentiment.toUpperCase();
    if (upper.includes("BEAR") || upper.includes("악재") || upper.includes("NEGATIVE") || upper.includes("RISK")) return true;
    if (upper.includes("BULL") || upper.includes("호재") || upper.includes("POSITIVE")) return false;
  }
  if (item.severity?.toUpperCase() === "HIGH") return true;
  const text = `${item.title} ${item.detail}`;
  return BEARISH_HINT_WORDS.some((w) => text.includes(w));
}

function stanceStyle(stance: string) {
  if (stance.includes("주의")) return "border-amber-300/30 bg-amber-400/10 text-amber-200";
  if (stance.includes("양호") || stance.includes("긍정") || stance.includes("매수")) {
    return "border-emerald-300/30 bg-emerald-300/10 text-emerald-200";
  }
  return "border-cyan-300/30 bg-cyan-400/10 text-cyan-200";
}

const sourceTime = new Intl.DateTimeFormat("ko-KR", { timeZone: "Asia/Seoul", dateStyle: "short", timeStyle: "short" });

function SourceList({ sources }: { sources?: ReportSource[] | null }) {
  if (!sources?.length) return null;
  return (
    <ul className="mt-2 grid gap-1 text-[11px] text-zinc-400 [overflow-wrap:anywhere]">
      {sources.map((source) => (
        <li key={source.url ?? source.title}>
          근거 · {source.publisher} ·{" "}
          {source.url && /^https?:\/\//i.test(source.url)
            ? <a href={source.url} target="_blank" rel="noopener noreferrer" className="inline-block py-1 text-cyan-200 underline">{source.title}</a>
            : source.title}
        </li>
      ))}
    </ul>
  );
}

function OpinionResults({ results }: { results: OpinionResult[] }) {
  return (
    <div className="rounded-lg border border-white/10 bg-white/[0.03] p-3.5">
      <h4 className="text-xs font-semibold text-zinc-200">🔎 지난 의견은 맞았을까</h4>
      <ul className="mt-2 grid gap-1.5 text-xs text-zinc-300 sm:grid-cols-2">
        {results.map((result) => (
          <li key={`${result.positive}-${result.weeks}`}>
            <strong className="font-medium text-zinc-100">{result.positive ? "긍정" : "주의"} 의견 {result.weeks}주 뒤</strong>
            {" · "}{result.count}건 중 {result.matched}건 맞음 · 평균 {formatPercent(result.averageChangePct, true)}
            {result.count < 10 ? <span className="text-zinc-500"> (표본 적음)</span> : null}
          </li>
        ))}
      </ul>
      <p className="mt-2 text-[11px] text-zinc-500">최근 13주 의견 기준. 긍정은 오르면, 주의는 내리면 맞은 것으로 봅니다. 시장 전체 등락은 반영하지 않았습니다.</p>
    </div>
  );
}

function DirectionCard({ bullish, side }: { bullish: boolean; side: BriefingSide }) {
  const direction = bullish ? "호재" : "악재";
  return (
    <section className="min-w-0 rounded-lg border border-white/10 bg-white/[0.02] p-3 [overflow-wrap:anywhere]">
      <h4 className={cn("mb-3 font-semibold", bullish ? "text-rose-300" : "text-sky-300")}>{direction}</h4>
      {side.errorMessage ? (
        <div className="text-sm text-zinc-300">
          <p role="alert">{direction}를 생성하지 못했습니다. 잠시 후 브리핑을 다시 생성해 주세요.</p>
          <details className="mt-2 text-xs">
            <summary className="cursor-pointer">오류 상세 보기</summary>
            <p className="mt-2 max-h-40 overflow-y-auto">{side.errorMessage}</p>
          </details>
        </div>
      ) : side.items.length === 0 ? (
        <p className="text-sm text-zinc-400">확인된 {direction}가 없습니다.</p>
      ) : (
        <ul className="grid gap-3">
          {side.items.map((item) => (
            <li key={item.symbol + item.name} className="grid min-w-0 gap-2 rounded-md bg-surface-900/70 p-3 text-sm text-zinc-200">
              <div className="flex flex-wrap items-baseline justify-between gap-x-2">
                <h5 className="font-semibold text-zinc-50">{item.name} <span className="text-xs text-zinc-400">{item.symbol}</span></h5>
                <span className={cn("font-mono tabular-nums", bullish ? "text-rose-400" : "text-sky-400")}>
                  {formatPercent(item.changePct, true)}
                </span>
              </div>
              {item.comparisonPct != null && <p className="text-xs text-zinc-400">비교 · {item.comparisonName} {formatPercent(item.comparisonPct, true)}</p>}
              {item.event && <p><strong>확인된 사건</strong> · {item.event}</p>}
              <p><strong>{item.event ? "가능한 영향" : "관측된 흐름"}</strong> · {item.explanation}</p>
              {item.watchPoint && <p className="text-xs text-zinc-400">확인할 조건 · {item.watchPoint}</p>}
              <p className="text-xs text-zinc-400">시세 · {item.priceSource}</p>
              {item.sources.map((source) => (
                <p key={source.url ?? source.title} className="text-xs text-zinc-400">
                  {source.publisher} · {sourceTime.format(new Date(source.publishedAt))} KST ·{" "}
                  {source.url && /^https?:\/\//i.test(source.url)
                    ? <a href={source.url} target="_blank" rel="noopener noreferrer" className="text-cyan-200 underline">{source.title}</a>
                    : source.title}
                </p>
              ))}
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}
