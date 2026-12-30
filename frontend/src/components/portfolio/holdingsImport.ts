import type { HoldingsPreviewLine, Instrument, InstrumentInput, ParsedHolding } from "../../services/portfolioApi";
import { findExactStock, normalize, type SearchStock } from "./instrumentCatalog";
import { parseNumber } from "./labels";

/** Keeps one request below the reverse proxy's default 1 MB body limit. */
const MAX_BASE64_LENGTH = 950_000;
const MAX_WIDTH = 1080;
const MAX_HEIGHT = 14_000;

/** Shrinks a screenshot to JPEG and blacks out the top part before it leaves the device. */
export async function toMaskedJpeg(file: File, maskPercent: number): Promise<string> {
  const image = await createImageBitmap(file).catch(() => {
    throw new Error("이 사진 형식은 읽을 수 없습니다. 화면 캡처(PNG·JPEG)를 사용하세요.");
  });
  try {
    let scale = Math.min(1, MAX_WIDTH / image.width, MAX_HEIGHT / image.height);
    const canvas = document.createElement("canvas");
    const context = canvas.getContext("2d");
    if (!context) throw new Error("사진을 처리하지 못했습니다.");
    for (let attempt = 0; attempt < 4; attempt++, scale *= 0.75) {
      canvas.width = Math.max(1, Math.round(image.width * scale));
      canvas.height = Math.max(1, Math.round(image.height * scale));
      context.fillStyle = "#fff";
      context.fillRect(0, 0, canvas.width, canvas.height);
      context.drawImage(image, 0, 0, canvas.width, canvas.height);
      context.fillStyle = "#000";
      context.fillRect(0, 0, canvas.width, Math.ceil((canvas.height * maskPercent) / 100));
      for (const quality of [0.85, 0.65]) {
        const base64 = canvas.toDataURL("image/jpeg", quality).split(",")[1] ?? "";
        if (base64 && base64.length <= MAX_BASE64_LENGTH) return base64;
      }
    }
    throw new Error("사진이 너무 큽니다. 화면을 나눠서 캡처해 주세요.");
  } finally {
    image.close();
  }
}

/** Overlapping captures repeat holdings; a row cut off at the edge is completed from the other capture. */
export function mergeParsed(rows: ParsedHolding[]): ParsedHolding[] {
  const agrees = (a: number | null, b: number | null) => a == null || b == null || a === b;
  const merged: ParsedHolding[] = [];
  for (const row of rows) {
    const index = merged.findIndex((other) =>
      normalize(other.name) === normalize(row.name) && other.currency === row.currency
      && agrees(other.quantity, row.quantity) && agrees(other.avgPrice, row.avgPrice));
    if (index < 0) {
      merged.push(row);
      continue;
    }
    const other = merged[index];
    merged[index] = {
      ...other,
      code: other.code ?? row.code,
      quantity: other.quantity ?? row.quantity,
      avgPrice: other.avgPrice ?? row.avgPrice,
      currentPrice: other.currentPrice ?? row.currentPrice,
    };
  }
  return merged;
}

export type ReviewRow = {
  key: number;
  /** Name as printed on the capture; empty for a row the owner added. */
  screenName: string;
  code: string | null;
  currency: "KRW" | "USD" | null;
  quantity: string;
  avgPrice: string;
  currentPrice: number | null;
  stock: SearchStock | null;
};

export const stockCurrency = (stock: SearchStock) => (stock.market === "KRX" ? "KRW" : "USD");

/** Prices read in another currency than the stock trades in are dropped, never converted by guess. */
export function withStock(row: ReviewRow, stock: SearchStock): ReviewRow {
  const mismatch = row.currency != null && row.currency !== stockCurrency(stock);
  return mismatch ? { ...row, stock, avgPrice: "", currentPrice: null } : { ...row, stock };
}

export function toReviewRow(key: number, parsed: ParsedHolding, instruments: Instrument[]): ReviewRow {
  const row: ReviewRow = {
    key,
    screenName: parsed.name,
    code: parsed.code,
    currency: parsed.currency,
    quantity: parsed.quantity?.toString() ?? "",
    avgPrice: parsed.avgPrice?.toString() ?? "",
    currentPrice: parsed.currentPrice,
    stock: null,
  };
  const stock = findExactStock(parsed.name, instruments) ?? (parsed.code ? findExactStock(parsed.code, instruments) : null);
  return stock ? withStock(row, stock) : row;
}

const ETF_BRANDS = /^(KODEX|TIGER|ACE|RISE|SOL|PLUS|KOSEF|KIWOOM|HANARO|TIMEFOLIO|TIME|KBSTAR|ARIRANG|1Q)\b|ETF/i;

/** Starting values for the registration form; the owner reviews every field before saving. */
export function instrumentDraft(row: ReviewRow): Partial<InstrumentInput> {
  const foreign = row.currency === "USD";
  return {
    name: row.screenName,
    symbol: row.code?.toUpperCase() ?? "",
    market: foreign ? "NASDAQ" : "KRX",
    instrumentType: ETF_BRANDS.test(row.screenName) ? "ETF" : "STOCK",
    exposureRegion: foreign || /미국|나스닥|S&P/i.test(row.screenName) ? "US" : "KR",
    fxHedged: /\(H\)/i.test(row.screenName),
  };
}

export function rowProblem(row: ReviewRow): string | null {
  if (!row.stock) return "종목을 선택하세요";
  if (!((parseNumber(row.quantity) ?? 0) > 0)) return "수량을 확인하세요";
  if (!((parseNumber(row.avgPrice) ?? 0) > 0)) return "평단을 확인하세요";
  return null;
}

/** A suggested entry with the parts the owner may correct. */
export type DraftLine = HoldingsPreviewLine & { selected: boolean; priceText: string; fxText: string; usd: boolean };

export function toDraft(line: HoldingsPreviewLine, foreign: boolean): DraftLine {
  return {
    ...line,
    selected: line.type != null && line.change !== "MISSING",
    priceText: line.price?.toString() ?? "",
    fxText: line.fxRate?.toString() ?? "",
    usd: foreign,
  };
}

/** Settled won, rounded like the server; null while price or rate is missing. */
export function lineAmount(line: DraftLine): number | null {
  const price = parseNumber(line.priceText);
  const fxRate = parseNumber(line.fxText);
  if (line.quantity == null || !price || !fxRate || price <= 0 || fxRate <= 0) return null;
  return Math.round(line.quantity * price * fxRate);
}

/** Won cash once the selected entries are saved. Opening positions and dollar trades do not move it. */
export function cashAfter(ledgerCash: number, lines: DraftLine[]): number {
  return lines.filter((line) => line.selected && !line.usd).reduce((cash, line) => {
    const amount = lineAmount(line) ?? 0;
    return line.type === "BUY" ? cash - amount : line.type === "SELL" ? cash + amount : cash;
  }, ledgerCash);
}
