import { useCallback, useMemo, useState, type FormEvent } from "react";
import { usePortfolioErrorHandler, usePortfolioResource } from "../../hooks/usePortfolioResource";
import {
  portfolioApi,
  type InstrumentType,
  type Market,
  type RadarQuoteItem,
  type WatchlistItem,
} from "../../services/portfolioApi";
import { cn } from "../../utils/cn";
import { ActionButton, EmptyState, Field, FormMessage, Panel, SelectInput, TextInput } from "./fields";
import { decimalHintPercent, formatNumber, formatPercent, profitClassName } from "./labels";

type RadarScope = "US" | "KR";
type WatchScope = "ALL" | "US" | "KR";

type PresetStock = {
  symbol: string;
  name: string;
  market: Market;
  instrumentType: InstrumentType;
  tag: string;
};

const QUICK_PRESETS: PresetStock[] = [
  { symbol: "NVDA", name: "엔비디아", market: "NASDAQ", instrumentType: "STOCK", tag: "🇺🇸 AI 반도체" },
  { symbol: "AAPL", name: "애플", market: "NASDAQ", instrumentType: "STOCK", tag: "🇺🇸 빅테크" },
  { symbol: "MSFT", name: "마이크로소프트", market: "NASDAQ", instrumentType: "STOCK", tag: "🇺🇸 클라우드·AI" },
  { symbol: "TSLA", name: "테슬라", market: "NASDAQ", instrumentType: "STOCK", tag: "🇺🇸 전기차·로봇" },
  { symbol: "AMZN", name: "아마존", market: "NASDAQ", instrumentType: "STOCK", tag: "🇺🇸 소비·클라우드" },
  { symbol: "META", name: "메타", market: "NASDAQ", instrumentType: "STOCK", tag: "🇺🇸 AI·플랫폼" },
  { symbol: "SCHD", name: "미국 배당다우존스(SCHD)", market: "AMEX", instrumentType: "ETF", tag: "🇺🇸 배당성장" },
  { symbol: "QQQM", name: "나스닥100(QQQM)", market: "NASDAQ", instrumentType: "ETF", tag: "🇺🇸 기술지수" },
  { symbol: "005930", name: "삼성전자", market: "KRX", instrumentType: "STOCK", tag: "🇰🇷 반도체" },
  { symbol: "000660", name: "SK하이닉스", market: "KRX", instrumentType: "STOCK", tag: "🇰🇷 HBM·메모리" },
  { symbol: "035420", name: "NAVER", market: "KRX", instrumentType: "STOCK", tag: "🇰🇷 인터넷·AI" },
  { symbol: "373220", name: "LG에너지솔루션", market: "KRX", instrumentType: "STOCK", tag: "🇰🇷 2차전지" },
  { symbol: "207940", name: "삼성바이오로직스", market: "KRX", instrumentType: "STOCK", tag: "🇰🇷 바이오" },
  { symbol: "012450", name: "한화에어로스페이스", market: "KRX", instrumentType: "STOCK", tag: "🇰🇷 방산" },
  { symbol: "458730", name: "TIGER 미국배당다우존스", market: "KRX", instrumentType: "ETF", tag: "🇰🇷 월배당 ETF" },
];

function formatTradingValue(value: number | null, currency: string): string | null {
  if (value == null || value <= 0) return null;
  if (currency === "KRW") {
    if (value >= 100_000_000) {
      const eok = Math.round(value / 100_000_000);
      return `${eok.toLocaleString("ko-KR")}억`;
    }
    return `${Math.round(value / 10_000).toLocaleString("ko-KR")}만`;
  }
  if (value >= 1_000_000_000) {
    return `$${(value / 1_000_000_000).toFixed(1)}B`;
  }
  if (value >= 1_000_000) {
    return `$${Math.round(value / 1_000_000).toLocaleString("ko-KR")}M`;
  }
  return `$${Math.round(value).toLocaleString("ko-KR")}`;
}

function tileTone(changePct: number | null): string {
  if (changePct == null || changePct === 0) return "border-white/[0.08] bg-white/[0.02]";
  if (changePct >= 2) return "border-rose-400/35 bg-rose-400/[0.09]";
  if (changePct > 0) return "border-rose-400/20 bg-rose-400/[0.04]";
  if (changePct <= -2) return "border-sky-400/35 bg-sky-400/[0.09]";
  return "border-sky-400/20 bg-sky-400/[0.04]";
}

type WatchlistRadarPanelProps = {
  showDecimals: boolean;
  onSelectInstrument: (instrumentId: number) => void;
  onCreateAlert?: (instrumentId: number) => void;
  onAskCoach?: (prompt: string) => void;
};

export function WatchlistRadarPanel({
  showDecimals,
  onSelectInstrument,
  onCreateAlert,
  onAskCoach,
}: WatchlistRadarPanelProps) {
  const [radarScope, setRadarScope] = useState<RadarScope>(() => {
    const hourKst = Number(
      new Intl.DateTimeFormat("en-US", { timeZone: "Asia/Seoul", hour: "numeric", hour12: false }).format(new Date()),
    );
    return hourKst >= 9 && hourKst < 18 ? "KR" : "US";
  });
  const [watchScope, setWatchScope] = useState<WatchScope>("ALL");
  const [refreshing, setRefreshing] = useState(false);
  const [addingOpen, setAddingOpen] = useState(false);
  const [busySymbol, setBusySymbol] = useState<string | null>(null);
  const [editingMemoItem, setEditingMemoItem] = useState<WatchlistItem | null>(null);
  const [memoDraft, setMemoDraft] = useState("");
  const [customMarket, setCustomMarket] = useState<Market>("NASDAQ");
  const [customType, setCustomType] = useState<InstrumentType>("STOCK");
  const [customSymbol, setCustomSymbol] = useState("");
  const [customName, setCustomName] = useState("");
  const [customMemo, setCustomMemo] = useState("");
  const [feedback, setFeedback] = useState<{ error?: string; success?: string }>({});

  const loadRadar = useCallback(() => portfolioApi.getMarketRadar(false), []);
  const { data, error, loading, reload } = usePortfolioResource(loadRadar);
  const handleError = usePortfolioErrorHandler();

  const benchmarks = radarScope === "US" ? (data?.usBenchmarks ?? []) : (data?.krBenchmarks ?? []);
  const sectorLeaders = radarScope === "US" ? (data?.usSectorLeaders ?? []) : (data?.krSectorLeaders ?? []);
  const topTraded = radarScope === "US" ? (data?.usTopTraded ?? []) : (data?.krTopTraded ?? []);

  const filteredWatchlist = useMemo(() => {
    const all = data?.watchlist ?? [];
    if (watchScope === "ALL") return all;
    if (watchScope === "KR") return all.filter((item) => item.market === "KRX");
    return all.filter((item) => item.market !== "KRX");
  }, [data, watchScope]);

  const watchedSymbolSet = useMemo(() => {
    return new Set((data?.watchlist ?? []).map((w) => w.symbol.toUpperCase()));
  }, [data]);

  async function handleForceRefresh() {
    setRefreshing(true);
    setFeedback({});
    try {
      await portfolioApi.getMarketRadar(true);
      await reload();
      setFeedback({ success: "미장·국장 시장 레이더 시세를 최신으로 갱신했습니다." });
    } catch (err) {
      setFeedback({ error: handleError(err) });
    } finally {
      setRefreshing(false);
    }
  }

  async function handleQuickWatch(stock: {
    symbol: string;
    name: string;
    market: Market;
    instrumentType?: InstrumentType;
    watchMemo?: string | null;
  }) {
    setBusySymbol(stock.symbol);
    setFeedback({});
    try {
      const added = await portfolioApi.quickAddWatch(stock);
      await reload();
      setFeedback({ success: `⭐ ${added.name} (${added.symbol})을(를) 관심 종목에 추가했습니다.` });
    } catch (err) {
      setFeedback({ error: handleError(err) });
    } finally {
      setBusySymbol(null);
    }
  }

  async function handleUnwatch(item: WatchlistItem) {
    setBusySymbol(item.symbol);
    setFeedback({});
    try {
      await portfolioApi.updateInstrumentWatch(item.instrumentId, false, item.watchMemo);
      await reload();
      setFeedback({ success: `${item.name} 관심 종목을 해제했습니다.` });
    } catch (err) {
      setFeedback({ error: handleError(err) });
    } finally {
      setBusySymbol(null);
    }
  }

  async function handleSaveMemo() {
    if (!editingMemoItem) return;
    setBusySymbol(editingMemoItem.symbol);
    try {
      await portfolioApi.updateInstrumentWatch(editingMemoItem.instrumentId, true, memoDraft.trim() || null);
      setEditingMemoItem(null);
      await reload();
    } catch (err) {
      setFeedback({ error: handleError(err) });
    } finally {
      setBusySymbol(null);
    }
  }

  async function handleCustomSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!customSymbol.trim() || !customName.trim()) return;
    await handleQuickWatch({
      symbol: customSymbol.trim().toUpperCase(),
      name: customName.trim(),
      market: customMarket,
      instrumentType: customType,
      watchMemo: customMemo.trim() || null,
    });
    setCustomSymbol("");
    setCustomName("");
    setCustomMemo("");
  }

  function formatItemPrice(price: number | null, currency: string): string {
    if (price == null) return "시세 대기";
    if (currency === "KRW") {
      return `${formatNumber(price, showDecimals)}원`;
    }
    return `$${formatNumber(price, true)}`;
  }

  function renderRadarTile(item: RadarQuoteItem) {
    const isBusy = busySymbol === item.symbol;
    return (
      <div
        key={`${item.market}-${item.symbol}`}
        className={cn("grid gap-1.5 rounded-xl border p-3 transition", tileTone(item.dailyChangePct))}
      >
        <div className="flex items-start justify-between gap-2">
          <div className="min-w-0">
            <span className="block text-[10px] font-medium text-zinc-400">{item.sector}</span>
            <p className="truncate text-[13px] font-semibold text-zinc-100">{item.name}</p>
          </div>
          {item.held ? (
            <span className="shrink-0 rounded bg-emerald-300/15 px-1.5 py-0.5 text-[10px] font-medium text-emerald-200">
              보유 중
            </span>
          ) : item.watched ? (
            <span className="shrink-0 rounded bg-amber-300/15 px-1.5 py-0.5 text-[10px] font-medium text-amber-200">
              ⭐ 관심
            </span>
          ) : (
            <button
              type="button"
              disabled={isBusy}
              onClick={() =>
                void handleQuickWatch({
                  symbol: item.symbol,
                  name: item.name,
                  market: item.market,
                  instrumentType: item.sector === "지수" || item.sector === "안전자산" || item.sector === "채권" ? "ETF" : "STOCK",
                })
              }
              title="관심 종목에 추가"
              className="shrink-0 rounded-md border border-white/10 bg-white/[0.04] px-1.5 py-0.5 text-[10px] text-zinc-300 transition hover:border-amber-300/40 hover:text-amber-200 disabled:opacity-40"
            >
              {isBusy ? "…" : "+ 관심"}
            </button>
          )}
        </div>

        <div className="flex items-baseline justify-between gap-2 font-mono tabular-nums">
          <span className="text-xs text-zinc-200">{formatItemPrice(item.price, item.tradingCurrency)}</span>
          <span
            title={decimalHintPercent(item.dailyChangePct, showDecimals)}
            className={cn("text-xs font-semibold", profitClassName(item.dailyChangePct))}
          >
            {item.dailyChangePct != null ? formatPercent(item.dailyChangePct, showDecimals) : "—"}
          </span>
        </div>
      </div>
    );
  }

  return (
    <Panel
      title="미장 · 국장 시장 레이더 & 관심 종목"
      description="보유 종목 외에도 주요 섹터 대표주(A안), 당일 거래대금 TOP 5 수급 주도주(B안), 내가 찜한 관심 종목의 호재·악재를 함께 추적합니다."
      actions={
        <div className="flex flex-wrap items-center gap-2">
          <div className="inline-flex rounded-lg border border-white/10 bg-white/[0.02] p-0.5 text-xs">
            <button
              type="button"
              onClick={() => setRadarScope("US")}
              className={cn(
                "rounded-md px-2.5 py-1 font-medium transition",
                radarScope === "US" ? "bg-white/10 text-emerald-100" : "text-zinc-400 hover:text-zinc-100",
              )}
            >
              🇺🇸 미장 레이더
            </button>
            <button
              type="button"
              onClick={() => setRadarScope("KR")}
              className={cn(
                "rounded-md px-2.5 py-1 font-medium transition",
                radarScope === "KR" ? "bg-white/10 text-emerald-100" : "text-zinc-400 hover:text-zinc-100",
              )}
            >
              🇰🇷 국장 레이더
            </button>
          </div>
          {data?.kisConfigured ? (
            <ActionButton disabled={refreshing} onClick={() => void handleForceRefresh()}>
              {refreshing ? "갱신 중…" : "레이더 갱신"}
            </ActionButton>
          ) : null}
        </div>
      }
    >
      <div className="grid gap-6">
        <FormMessage error={feedback.error ?? error} success={feedback.success} />

        {/* Layer A + B: Market Radar (Indices + Sector Leaders 6 + Top Traded 5) */}
        {!data && loading ? (
          <div className="grid grid-cols-2 gap-2.5 sm:grid-cols-3 lg:grid-cols-5">
            {Array.from({ length: 6 }).map((_, idx) => (
              <div key={idx} className="h-20 animate-pulse rounded-xl bg-white/[0.04]" />
            ))}
          </div>
        ) : data && !data.kisConfigured ? (
          <p className="rounded-xl border border-white/10 bg-white/[0.02] px-3.5 py-2.5 text-xs text-zinc-400">
            KIS API 키가 연결되면 미장·국장 대표 섹터 6종과 당일 거래대금 TOP 5 수급 레이더가 자동으로 표시됩니다.
          </p>
        ) : (
          <div className="grid gap-4">
            {/* Benchmarks + Sector Leaders Heatmap */}
            <div className="grid gap-2">
              <div className="flex items-center justify-between text-xs text-zinc-400">
                <span className="font-medium text-zinc-300">
                  {radarScope === "US" ? "🇺🇸 미국 지수 & 핵심 섹터 대표주" : "🇰🇷 한국 지수 & 핵심 섹터 대표주"}
                </span>
                <span className="text-[11px] text-zinc-500">10분 캐시 · 강세 빨강 / 약세 파랑</span>
              </div>
              {benchmarks.length === 0 && sectorLeaders.length === 0 ? (
                <EmptyState>시세 데이터를 불러오지 못했습니다. 잠시 후 레이더 갱신을 눌러보세요.</EmptyState>
              ) : (
                <div className="grid grid-cols-2 gap-2 sm:grid-cols-3 lg:grid-cols-5">
                  {[...benchmarks, ...sectorLeaders].map(renderRadarTile)}
                </div>
              )}
            </div>

            {/* Option B: Top-Traded 5 Leaders (Bullish & Bearish Heavy Volume) */}
            {topTraded.length > 0 ? (
              <div className="grid gap-2 rounded-xl border border-white/[0.08] bg-white/[0.02] p-3.5">
                <div className="flex flex-wrap items-center justify-between gap-2 text-xs">
                  <span className="font-medium text-zinc-200">
                    🔥 {radarScope === "US" ? "미국 당일 거래대금 TOP 5 (수급 주도·급변동)" : "한국 당일 거래대금 TOP 5 (수급 주도·급변동)"}
                  </span>
                  <span className="text-[11px] text-zinc-500">동전주·스팩·레버리지 제외</span>
                </div>
                <div className="grid gap-1.5 sm:grid-cols-2 lg:grid-cols-5">
                  {topTraded.map((item, idx) => {
                    const tv = formatTradingValue(item.tradingValue, item.tradingCurrency);
                    const isBear = (item.dailyChangePct ?? 0) < 0;
                    const isBusy = busySymbol === item.symbol;
                    return (
                      <div
                        key={`top-${item.market}-${item.symbol}`}
                        className={cn("flex flex-col justify-between gap-2 rounded-xl border p-3 text-xs", tileTone(item.dailyChangePct))}
                      >
                        <div>
                          <div className="flex items-center justify-between gap-1.5">
                            <span className="font-mono text-[10px] text-zinc-400">#{idx + 1} {item.symbol}</span>
                            <span
                              className={cn(
                                "rounded px-1.5 py-0.5 text-[10px] font-medium",
                                isBear ? "bg-sky-400/15 text-sky-200" : "bg-rose-400/15 text-rose-200",
                              )}
                            >
                              {isBear ? "🚨 하방·매물" : "📈 수급 강세"}
                            </span>
                          </div>
                          <p className="mt-1 truncate font-semibold text-zinc-100">{item.name}</p>
                        </div>

                        <div>
                          <div className="flex items-baseline justify-between font-mono tabular-nums">
                            <span className="text-zinc-200">{formatItemPrice(item.price, item.tradingCurrency)}</span>
                            <span className={cn("font-semibold", profitClassName(item.dailyChangePct))}>
                              {item.dailyChangePct != null ? formatPercent(item.dailyChangePct, showDecimals) : "—"}
                            </span>
                          </div>
                          {tv ? <p className="mt-0.5 text-[10px] text-zinc-400">거래대금 {tv}</p> : null}

                          <div className="mt-2 flex items-center gap-1.5 border-t border-white/[0.06] pt-2">
                            {item.instrumentId != null ? (
                              <button
                                type="button"
                                onClick={() => onSelectInstrument(item.instrumentId!)}
                                className="rounded bg-white/[0.06] px-2 py-0.5 text-[10px] text-zinc-200 hover:bg-white/10"
                              >
                                차트
                              </button>
                            ) : null}
                            {!item.held && !item.watched ? (
                              <button
                                type="button"
                                disabled={isBusy}
                                onClick={() =>
                                  void handleQuickWatch({
                                    symbol: item.symbol,
                                    name: item.name,
                                    market: item.market,
                                    instrumentType: "STOCK",
                                  })
                                }
                                className="rounded bg-white/[0.06] px-2 py-0.5 text-[10px] text-amber-200 hover:bg-amber-300/20 disabled:opacity-40"
                              >
                                ⭐ 관심
                              </button>
                            ) : null}
                            {onAskCoach ? (
                              <button
                                type="button"
                                onClick={() =>
                                  onAskCoach(
                                    `${item.name}(${item.symbol}) 종목이 오늘 거래대금 상위에 올랐는데(등락률 ${item.dailyChangePct ?? 0}%), 내 현재 계좌 비중과 비교했을 때 관심을 가져볼 만한지 호재와 악재(리스크) 양쪽 관점으로 냉정하게 분석해 줘.`,
                                  )
                                }
                                className="ml-auto rounded bg-emerald-300/15 px-2 py-0.5 text-[10px] font-medium text-emerald-200 hover:bg-emerald-300/25"
                              >
                                💬 코치
                              </button>
                            ) : null}
                          </div>
                        </div>
                      </div>
                    );
                  })}
                </div>
              </div>
            ) : null}
          </div>
        )}

        {/* Layer 1: Owner Watchlist */}
        <div className="grid gap-3 border-t border-white/10 pt-5">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div>
              <h3 className="text-sm font-semibold text-zinc-100">👀 내 관심 종목 (미장 · 국장)</h3>
              <p className="text-xs text-zinc-400">
                등록한 관심 종목은 KIS 시세 자동 수집·백필·목표가 알림 및 아침/오후 AI 브리핑에 자동 포함됩니다.
              </p>
            </div>
            <div className="flex flex-wrap items-center gap-2">
              <div className="inline-flex rounded-lg border border-white/10 bg-white/[0.02] p-0.5 text-xs">
                {(
                  [
                    { id: "ALL", label: "전체" },
                    { id: "US", label: "🇺🇸 미장" },
                    { id: "KR", label: "🇰🇷 국장" },
                  ] as const
                ).map((tab) => (
                  <button
                    key={tab.id}
                    type="button"
                    onClick={() => setWatchScope(tab.id)}
                    className={cn(
                      "rounded-md px-2.5 py-1 font-medium transition",
                      watchScope === tab.id ? "bg-white/10 text-zinc-50" : "text-zinc-400 hover:text-zinc-100",
                    )}
                  >
                    {tab.label}
                  </button>
                ))}
              </div>
              <ActionButton variant="primary" onClick={() => setAddingOpen((v) => !v)}>
                {addingOpen ? "닫기" : "+ 관심 종목 추가"}
              </ActionButton>
            </div>
          </div>

          {addingOpen ? (
            <div className="grid gap-4 rounded-xl border border-emerald-300/25 bg-emerald-300/[0.03] p-4">
              <div>
                <p className="text-xs font-medium text-zinc-200">원클릭 인기 종목 빠른 추가</p>
                <div className="mt-2 flex flex-wrap gap-1.5">
                  {QUICK_PRESETS.map((preset) => {
                    const already = watchedSymbolSet.has(preset.symbol);
                    const busy = busySymbol === preset.symbol;
                    return (
                      <button
                        key={`${preset.market}-${preset.symbol}`}
                        type="button"
                        disabled={already || busy}
                        onClick={() => void handleQuickWatch(preset)}
                        className={cn(
                          "rounded-lg border px-2.5 py-1 text-xs transition",
                          already
                            ? "border-emerald-300/30 bg-emerald-300/10 text-emerald-200 opacity-70"
                            : "border-white/10 bg-surface-900/80 text-zinc-200 hover:border-amber-300/40 hover:text-amber-100",
                        )}
                      >
                        <span className="mr-1 text-[10px] text-zinc-400">{preset.tag}</span>
                        <span className="font-medium">{preset.name}</span>
                        {already ? " ✓" : busy ? " …" : " +"}
                      </button>
                    );
                  })}
                </div>
              </div>

              <form className="grid gap-3 border-t border-white/10 pt-3 sm:grid-cols-2 lg:grid-cols-5 lg:items-end" onSubmit={handleCustomSubmit}>
                <Field label="시장">
                  <SelectInput value={customMarket} onChange={(e) => setCustomMarket(e.target.value as Market)}>
                    <option value="NASDAQ">미국 NASDAQ</option>
                    <option value="NYSE">미국 NYSE</option>
                    <option value="AMEX">미국 AMEX (ETF)</option>
                    <option value="KRX">한국 KRX</option>
                  </SelectInput>
                </Field>
                <Field label="유형">
                  <SelectInput value={customType} onChange={(e) => setCustomType(e.target.value as InstrumentType)}>
                    <option value="STOCK">주식</option>
                    <option value="ETF">ETF</option>
                  </SelectInput>
                </Field>
                <Field label={customMarket === "KRX" ? "종목코드 (6자리)" : "티커 (예: AVGO)"}>
                  <TextInput
                    required
                    maxLength={customMarket === "KRX" ? 6 : 10}
                    value={customSymbol}
                    onChange={(e) => setCustomSymbol(e.target.value.toUpperCase())}
                    placeholder={customMarket === "KRX" ? "005930" : "AVGO"}
                    className="font-mono uppercase"
                  />
                </Field>
                <Field label="종목명">
                  <TextInput
                    required
                    value={customName}
                    onChange={(e) => setCustomName(e.target.value)}
                    placeholder="예: 브로드컴"
                  />
                </Field>
                <div className="grid gap-2 sm:col-span-2 lg:col-span-1">
                  <ActionButton type="submit" variant="primary" disabled={busySymbol != null}>
                    직접 등록
                  </ActionButton>
                </div>
                <Field label="관심 메모 (선택 · 목표 매수가나 체크 포인트)" className="sm:col-span-2 lg:col-span-5">
                  <TextInput
                    maxLength={200}
                    value={customMemo}
                    onChange={(e) => setCustomMemo(e.target.value)}
                    placeholder="예: 120달러 이하 조정 시 ISA 계좌 분할매수 검토"
                  />
                </Field>
              </form>
            </div>
          ) : null}

          {filteredWatchlist.length === 0 ? (
            <EmptyState>
              등록된 관심 종목이 없습니다. 위 시장 레이더에서 `+ 관심`을 누르거나 `+ 관심 종목 추가`로 미장·국장 관심주를 담아보세요.
            </EmptyState>
          ) : (
            <div className="grid gap-2 sm:grid-cols-2 lg:grid-cols-3">
              {filteredWatchlist.map((item) => (
                <div
                  key={item.instrumentId}
                  className="flex flex-col justify-between gap-2.5 rounded-xl border border-white/10 bg-white/[0.02] p-3.5 transition hover:border-white/20"
                >
                  <div>
                    <div className="flex items-start justify-between gap-2">
                      <button
                        type="button"
                        onClick={() => onSelectInstrument(item.instrumentId)}
                        className="min-w-0 text-left"
                      >
                        <div className="flex flex-wrap items-center gap-1.5">
                          <span className="text-xs">{item.market === "KRX" ? "🇰🇷" : "🇺🇸"}</span>
                          <span className="truncate text-sm font-semibold text-zinc-100 hover:text-emerald-200">
                            {item.name}
                          </span>
                          <span className="font-mono text-xs text-zinc-500">{item.symbol}</span>
                        </div>
                      </button>
                      <div className="shrink-0 text-right font-mono tabular-nums">
                        <p className="text-sm font-semibold text-zinc-100">
                          {formatItemPrice(item.closePrice, item.tradingCurrency)}
                        </p>
                        <p className={cn("text-xs", profitClassName(item.dailyChangePct))}>
                          {item.dailyChangePct != null ? formatPercent(item.dailyChangePct, showDecimals) : item.priceDate ?? "—"}
                        </p>
                      </div>
                    </div>

                    {editingMemoItem?.instrumentId === item.instrumentId ? (
                      <div className="mt-2 flex items-center gap-1.5">
                        <TextInput
                          value={memoDraft}
                          maxLength={200}
                          onChange={(e) => setMemoDraft(e.target.value)}
                          placeholder="매수 검토 가격·이유 메모"
                        />
                        <ActionButton variant="primary" onClick={() => void handleSaveMemo()}>
                          저장
                        </ActionButton>
                      </div>
                    ) : item.watchMemo ? (
                      <p className="mt-1.5 rounded-lg bg-white/[0.03] px-2.5 py-1.5 text-xs text-zinc-300">
                        📌 {item.watchMemo}
                      </p>
                    ) : null}
                  </div>

                  <div className="flex flex-wrap items-center justify-between gap-1.5 border-t border-white/[0.06] pt-2 text-xs">
                    <div className="flex items-center gap-1.5">
                      <button
                        type="button"
                        onClick={() => onSelectInstrument(item.instrumentId)}
                        className="rounded-md bg-white/[0.05] px-2 py-1 text-[11px] text-zinc-200 hover:bg-white/10"
                      >
                        차트·분석
                      </button>
                      {onCreateAlert ? (
                        <button
                          type="button"
                          onClick={() => onCreateAlert(item.instrumentId)}
                          className="rounded-md bg-white/[0.05] px-2 py-1 text-[11px] text-cyan-200 hover:bg-cyan-300/15"
                        >
                          🔔 알림{item.activeAlertCount > 0 ? ` (${item.activeAlertCount})` : ""}
                        </button>
                      ) : null}
                      {onAskCoach ? (
                        <button
                          type="button"
                          onClick={() =>
                            onAskCoach(
                              `내 관심 종목인 ${item.name}(${item.symbol})${item.watchMemo ? ` [내 메모: ${item.watchMemo}]` : ""}에 대해 현재 내 계좌(ISA·DC 비중) 상황에서 신규 매수 후보로 적절한지 호재와 악재(리스크)를 모두 짚어 조언해 줘.`,
                            )
                          }
                          className="rounded-md bg-emerald-300/15 px-2 py-1 text-[11px] text-emerald-200 hover:bg-emerald-300/25"
                        >
                          💬 코치
                        </button>
                      ) : null}
                    </div>

                    <div className="flex items-center gap-1.5">
                      <button
                        type="button"
                        onClick={() => {
                          setEditingMemoItem(item);
                          setMemoDraft(item.watchMemo ?? "");
                        }}
                        className="text-[11px] text-zinc-400 hover:text-zinc-200"
                      >
                        메모
                      </button>
                      <button
                        type="button"
                        disabled={busySymbol === item.symbol}
                        onClick={() => void handleUnwatch(item)}
                        className="text-[11px] text-zinc-500 hover:text-rose-300"
                      >
                        해제
                      </button>
                    </div>
                  </div>
                </div>
              ))}
            </div>
          )}
        </div>
      </div>
    </Panel>
  );
}
