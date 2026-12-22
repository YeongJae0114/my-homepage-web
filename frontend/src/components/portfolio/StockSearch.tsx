import { useId, useState } from "react";
import type { Instrument } from "../../services/portfolioApi";
import { marketKey, searchStocks, type SearchStock } from "./instrumentCatalog";
import { assetClassLabels, regionLabels, taxTypeLabels } from "./labels";
import { ActionButton, TextInput } from "./fields";

type Props = {
  instruments: Instrument[];
  action: string;
  initialQuery?: string;
  disabled?: boolean;
  unavailable?: (stock: SearchStock) => string | undefined;
  onPick: (stock: SearchStock) => void;
  onManual?: () => void;
};

export function StockSearch({ instruments, action, initialQuery = "", disabled, unavailable, onPick, onManual }: Props) {
  const [query, setQuery] = useState(initialQuery);
  const [open, setOpen] = useState(initialQuery !== "");
  const [active, setActive] = useState(0);
  const [selected, setSelected] = useState<SearchStock>();
  const listId = useId();
  const matches = searchStocks(query, instruments);
  const index = Math.min(active, matches.length - 1);
  function select(stock: SearchStock) {
    setSelected(stock);
    setQuery(stock.name);
    setOpen(false);
  }
  const blocked = selected && (!selected.active ? "비활성 종목 · 설정에서 활성화" : unavailable?.(selected));
  return <div className="grid content-start gap-2 text-sm text-zinc-300">
    <label htmlFor={listId + "-input"}>종목 검색</label>
    <TextInput id={listId + "-input"} role="combobox" autoComplete="off" aria-autocomplete="list"
      aria-controls={listId} aria-expanded={open} disabled={disabled}
      aria-activedescendant={open && index >= 0 ? listId + index : undefined}
      placeholder="종목 이름, 티커 또는 코드" value={query}
      onChange={event => { setQuery(event.target.value); setOpen(true); setActive(0); setSelected(undefined); }}
      onKeyDown={event => {
        if (event.nativeEvent.isComposing || event.keyCode === 229) return;
        if (event.key === "ArrowDown" || event.key === "ArrowUp") {
          event.preventDefault();
          setActive(Math.max(0, Math.min(matches.length - 1, active + (event.key === "ArrowDown" ? 1 : -1))));
          setOpen(true);
        } else if (event.key === "Enter") {
          event.preventDefault();
          if (open && matches[index]) select(matches[index]);
        } else if (event.key === "Escape") setOpen(false);
      }} />
    <ul hidden={!open} id={listId} role="listbox" aria-label="검색 결과" className="max-h-52 overflow-y-auto">
      {matches.map((stock, i) => <li key={marketKey(stock)} id={listId + i} role="option"
        aria-selected={i === index} onClick={() => select(stock)}
        className={"cursor-pointer rounded p-2 " + (i === index ? "bg-white/10" : "")}>
        {stock.name} · {marketKey(stock)}
      </li>)}
    </ul>
    {open && query && !matches.length && <p>검색 결과가 없습니다. {onManual
      ? <button type="button" onClick={onManual} className="inline-flex min-h-11 items-center px-1 font-semibold text-cyan-200 underline">종목 직접 등록</button>
      : "아래에서 직접 입력하세요."}</p>}
    {selected && <>
      <small>{marketKey(selected)} · {regionLabels[selected.exposureRegion]} {assetClassLabels[selected.underlyingAssetClass]} · {taxTypeLabels[selected.taxType]}</small>
      <ActionButton disabled={disabled || !!blocked} onClick={() => onPick(selected)}>
        {blocked || (action === "거래 종목 선택" && !selected.id ? "종목 등록 후 선택" : action)}
      </ActionButton>
    </>}
  </div>;
}
