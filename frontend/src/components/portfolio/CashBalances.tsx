import type { Dashboard } from "../../services/portfolioApi";
import { cn } from "../../utils/cn";
import { formatKrw, formatUsd } from "./labels";

/** Won and dollars side by side; tapping shows them by account. A minus means an entry is missing. */
export function CashBalances({ cash, hidden }: { cash: NonNullable<Dashboard["cash"]>; hidden: boolean }) {
  if (cash.length === 0) return null;
  const sum = (key: "krw" | "usd" | "usdKrw") => cash.reduce((total, item) => total + item[key], 0);
  const won = (value: number) => <span className={cn(value < 0 && "text-amber-300")}>{hidden ? "₩•••••" : formatKrw(value)}</span>;
  const dollars = (value: number) => <span className={cn(value < 0 && "text-amber-300")}>{hidden ? "$•••••" : formatUsd(value)}</span>;
  return (
    <details className="rounded-xl border border-white/10 bg-surface-900/50 text-sm">
      <summary className="min-h-11 cursor-pointer px-4 py-2.5 text-zinc-300">
        현금
        <span className="float-right flex flex-wrap justify-end gap-x-3 font-mono tabular-nums text-zinc-100">
          <span><span className="font-sans text-xs text-zinc-400">원화 </span>{won(sum("krw"))}</span>
          <span><span className="font-sans text-xs text-zinc-400">달러 </span>{dollars(sum("usd"))}</span>
        </span>
      </summary>
      <ul className="grid gap-2 border-t border-white/[0.07] px-4 py-3">
        {cash.map((item) => (
          <li key={item.accountId} className="flex flex-wrap items-baseline justify-between gap-x-3 gap-y-0.5">
            <span className="text-zinc-300 [overflow-wrap:anywhere]">{item.accountName}</span>
            <span className="ml-auto text-right font-mono text-xs tabular-nums text-zinc-200">
              {won(item.krw)}
              {item.usd !== 0 ? <span className="block">{dollars(item.usd)} <span className="text-zinc-500">≈ {won(item.usdKrw)}</span></span> : null}
              {item.krw < 0 || item.usd < 0 ? <span className="block font-sans text-amber-300">빠진 기록 있음 · 거래 탭에서 현금 맞추기</span> : null}
            </span>
          </li>
        ))}
      </ul>
    </details>
  );
}
