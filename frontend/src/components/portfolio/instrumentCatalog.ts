import { ApiError } from "../../services/apiClient";
import { portfolioApi, type Instrument, type InstrumentInput, type InstrumentType, type Market } from "../../services/portfolioApi";

type PresetStock = {
  symbol: string;
  name: string;
  market: Market;
  instrumentType: InstrumentType;
  tag: string;
};

export const QUICK_PRESETS: PresetStock[] = [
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

// Listing references checked 2026-12-21:
// https://www.nasdaq.com/market-activity/stocks/pltr
// https://www.kakaocorp.com/ir/stockInformation?lang=ko
// https://www.tigeretf.com/upload/etf/20250804095126005665.pdf
const otherStocks: PresetStock[] = [
  { symbol: "PLTR", name: "팔란티어", market: "NASDAQ", instrumentType: "STOCK", tag: "" },
  { symbol: "035720", name: "카카오", market: "KRX", instrumentType: "STOCK", tag: "" },
  { symbol: "133690", name: "TIGER 미국나스닥100", market: "KRX", instrumentType: "ETF", tag: "" },
];

const aliases: Record<string, string> = {
  PLTR: "Palantir Technologies", "035720": "Kakao", "133690": "TIGER US Nasdaq 100",
  NVDA: "Nvidia", AAPL: "Apple", MSFT: "Microsoft", TSLA: "Tesla", AMZN: "Amazon",
  "005930": "Samsung Electronics", "000660": "SK Hynix", "035420": "네이버",
  "373220": "LG Energy Solution", "207940": "Samsung Biologics", "012450": "Hanwha Aerospace",
};

export function marketKey(stock: { market: Market; symbol: string }) {
  return stock.market + "/" + stock.symbol.toUpperCase();
}

export function catalogInput(stock: PresetStock): InstrumentInput {
  const domestic = stock.market === "KRX";
  const domesticStock = domestic && stock.instrumentType === "STOCK";
  // Both Korean ETFs in this curated list track US equities without currency hedging.
  return {
    market: stock.market, symbol: stock.symbol, name: stock.name, instrumentType: stock.instrumentType,
    underlyingAssetClass: "EQUITY", exposureRegion: domesticStock ? "KR" : "US", fxHedged: false,
    taxType: domesticStock ? "DOMESTIC_STOCK" : domestic ? "OTHER_ETF" : "FOREIGN_STOCK",
    priceSource: "KIS", active: true,
  };
}

export type SearchStock = InstrumentInput & { id?: number; aliases: string[] };
export const normalize = (value: string) => value.normalize("NFKC").toLowerCase().replace(/\s/g, "");

export function searchStocks(query: string, registered: Instrument[]): SearchStock[] {
  const key = normalize(query);
  if (!key) return [];
  const entries = new Map<string, SearchStock>();
  for (const preset of [...QUICK_PRESETS, ...otherStocks]) {
    entries.set(marketKey(preset), { ...catalogInput(preset), aliases: [preset.name, aliases[preset.symbol] ?? ""] });
  }
  for (const instrument of registered) {
    const previous = entries.get(marketKey(instrument));
    entries.set(marketKey(instrument), { ...instrument, aliases: previous?.aliases ?? [] });
  }
  function rank(stock: SearchStock) {
    if (normalize(stock.symbol) === key) return 0;
    const terms = [stock.name, ...stock.aliases, stock.symbol].map(normalize);
    if (terms.includes(key)) return 1;
    if (terms.some(term => term.startsWith(key))) return 2;
    return terms.some(term => term.includes(key)) ? 3 : 4;
  }
  return [...entries.values()].map(stock => ({ stock, score: rank(stock) }))
    .filter(item => item.score < 4).sort((a, b) => a.score - b.score)
    .slice(0, 12).map(item => item.stock);
}

/** Whole-name (or symbol) match only: a similar name may be a different fund. */
export function findExactStock(query: string, registered: Instrument[]): SearchStock | null {
  const key = normalize(query);
  return searchStocks(query, registered).find(stock => [stock.symbol, stock.name, ...stock.aliases].some(term => normalize(term) === key)) ?? null;
}

/** Id of the stock, registering it first when it only exists in the catalog. */
export async function ensureRegistered(stock: SearchStock): Promise<number> {
  if (stock.id) return stock.id;
  const { name, symbol, market, instrumentType, underlyingAssetClass, exposureRegion, taxType, fxHedged, active, priceSource } = stock;
  try {
    return (await portfolioApi.createInstrument({ name, symbol, market, instrumentType, underlyingAssetClass, exposureRegion, taxType, fxHedged, active, priceSource })).id;
  } catch (error) {
    if (!(error instanceof ApiError) || ![400, 409].includes(error.status)) throw error;
    const existing = (await portfolioApi.getInstruments()).find(item => item.active && marketKey(item) === marketKey(stock));
    if (!existing) throw error;
    return existing.id;
  }
}
