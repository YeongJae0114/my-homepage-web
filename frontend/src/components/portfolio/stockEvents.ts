import type { SourceCheck, StockEvent, StockEventInput } from "../../services/portfolioApi";
import { todayInSeoul } from "./labels";

export const eventStatus: Record<StockEvent["status"], { text: string; className: string }> = {
  CONFIRMED: { text: "확정", className: "border-emerald-300/30 text-emerald-200" },
  LIKELY: { text: "유력", className: "border-cyan-300/30 text-cyan-200" },
  ESTIMATED: { text: "예상", className: "border-white/15 text-zinc-300" },
  UNKNOWN: { text: "날짜 모름", className: "border-amber-300/30 text-amber-200" },
  OVERDUE: { text: "발표 대기", className: "border-amber-300/30 text-amber-200" },
  DONE: { text: "완료", className: "border-white/10 text-zinc-500" },
};

export function eventDates(event: { dateFrom: string | null; dateTo: string | null }): string {
  if (!event.dateFrom) return "수시";
  const short = (date: string) => date.slice(2).replaceAll("-", ".");
  return event.dateTo ? `${short(event.dateFrom)} ~ ${short(event.dateTo)}` : short(event.dateFrom);
}

export function daysLeft(event: StockEvent): string | null {
  if (!event.dateFrom || event.status === "DONE" || event.status === "OVERDUE") return null;
  const days = Math.round((Date.parse(event.dateFrom) - Date.parse(todayInSeoul())) / 86_400_000);
  if (days > 0) return `D-${days}`;
  return days === 0 ? "오늘" : event.dateTo && event.dateTo >= todayInSeoul() ? "기간 중" : "지남";
}

/** Dated first, in order; undated ones after them. */
export function byDate(a: StockEvent, b: StockEvent): number {
  return (a.dateFrom ?? "9999").localeCompare(b.dateFrom ?? "9999") || a.id - b.id;
}

export function toInput(event: StockEvent): StockEventInput {
  return {
    title: event.title,
    dateFrom: event.dateFrom,
    dateTo: event.dateTo,
    confirmed: event.status === "CONFIRMED",
    checklist: event.checklist,
    muted: event.muted,
    done: event.status === "DONE",
  };
}

export function sourceText(source: SourceCheck): string {
  const time = source.okAt
    ? new Date(source.okAt).toLocaleString("ko-KR", { timeZone: "Asia/Seoul", month: "numeric", day: "numeric", hour: "2-digit", minute: "2-digit", hour12: false })
    : null;
  if (source.state === "OK") return `✅ ${time} 확인`;
  if (source.state === "FAILED") return `⚠️ 확인 실패 (${source.note})${time ? ` · 마지막 성공 ${time}` : ""}`;
  return source.state === "OFF" ? `– ${source.note}` : "⏳ 10분 안에 찾습니다";
}
