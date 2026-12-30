import { useEffect, useRef, useState, type ChangeEvent, type ReactNode } from "react";
import { usePortfolioErrorHandler } from "../../hooks/usePortfolioResource";
import { ApiError } from "../../services/apiClient";
import {
  portfolioApi,
  type Account,
  type HoldingsPreview,
  type Instrument,
  type ParsedHolding,
  type TransactionInput,
  type TransactionType,
} from "../../services/portfolioApi";
import { cn } from "../../utils/cn";
import { ActionButton, Field, FormMessage, NumberInput, SelectInput, TextInput } from "./fields";
import {
  cashAfter,
  instrumentDraft,
  lineAmount,
  mergeParsed,
  rowProblem,
  stockCurrency,
  toDraft,
  toMaskedJpeg,
  toReviewRow,
  withStock,
  type DraftLine,
  type ReviewRow,
} from "./holdingsImport";
import { ensureRegistered, marketKey, type SearchStock } from "./instrumentCatalog";
import { InstrumentsPanel } from "./InstrumentsPanel";
import { accountTypeLabels, formatKrw, formatNumber, parseNumber, todayInSeoul, transactionTypeLabels } from "./labels";
import { StockSearch } from "./StockSearch";

type HoldingsImportSheetProps = {
  accounts: Account[];
  instruments: Instrument[];
  initialAccountId: number | null;
  onInstrumentsChanged: () => Promise<void>;
  onSaved: () => Promise<void>;
  onClose: () => void;
};

type Step = "photos" | "review" | "diff" | "done";
type Reading = { rows: ParsedHolding[]; cash: number | null };
/** reading is kept so a retry after one failed photo does not read (and bill) the others again. */
type Photo = { id: number; file: File; url: string; mask: number; reading: Reading | null };

const MAX_PHOTOS = 5;
const MEMO = "화면 캡처로 맞춤";
const steps: { id: Step; label: string }[] = [
  { id: "photos", label: "사진" },
  { id: "review", label: "확인" },
  { id: "diff", label: "저장" },
];
const changeLabels = { NEW: "새 종목", INCREASED: "늘어남", DECREASED: "줄어듦", MISSING: "캡처에 없음", SAME: "변화 없음" };

function readError(error: unknown): unknown {
  if (error instanceof ApiError && error.status === 413) return new Error("사진 용량이 커서 서버가 받지 못했습니다. 화면을 나눠 캡처해 주세요.");
  if (error instanceof ApiError && error.status === 504) return new Error("읽는 데 시간이 너무 오래 걸렸습니다. 다시 시도하세요.");
  return error;
}

export function HoldingsImportSheet({ accounts, instruments, initialAccountId, onInstrumentsChanged, onSaved, onClose }: HoldingsImportSheetProps) {
  const handleError = usePortfolioErrorHandler();
  const investmentAccounts = accounts.filter((account) => account.investment && !account.closedAt);
  const [chosenAccountId, setAccountId] = useState(initialAccountId ? String(initialAccountId) : "");
  const account = investmentAccounts.find((candidate) => String(candidate.id) === chosenAccountId)
    ?? (investmentAccounts.length === 1 ? investmentAccounts[0] : undefined);

  const [step, setStep] = useState<Step>("photos");
  const [photos, setPhotos] = useState<Photo[]>([]);
  const [rows, setRows] = useState<ReviewRow[]>([]);
  const [complete, setComplete] = useState(false);
  const [cashText, setCashText] = useState("");
  const [searchingKey, setSearchingKey] = useState<number | null>(null);
  const [registeringKey, setRegisteringKey] = useState<number | null>(null);
  const [preview, setPreview] = useState<HoldingsPreview | null>(null);
  const [lines, setLines] = useState<DraftLine[]>([]);
  const [tradeDate, setTradeDate] = useState(todayInSeoul());
  const [chosenCashType, setCashChoice] = useState("");
  const [busy, setBusy] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [savedCount, setSavedCount] = useState(0);
  const nextId = useRef(1);
  const scrollArea = useRef<HTMLDivElement>(null);
  const photoUrls = useRef(new Set<string>());

  useEffect(() => {
    const previousOverflow = document.body.style.overflow;
    const urls = photoUrls.current;
    document.body.style.overflow = "hidden";
    scrollArea.current?.focus();
    return () => {
      document.body.style.overflow = previousOverflow;
      urls.forEach((url) => URL.revokeObjectURL(url));
    };
  }, []);

  function requestClose() {
    if (busy) return;
    const unsaved = step !== "done" && (photos.length > 0 || rows.length > 0);
    if (unsaved && !window.confirm("아직 저장하지 않았습니다. 닫을까요?")) return;
    onClose();
  }

  useEffect(() => {
    function onKeyDown(event: KeyboardEvent) {
      if (event.key === "Escape") requestClose();
    }
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  });

  function goTo(next: Step) {
    setStep(next);
    setError(null);
    scrollArea.current?.scrollTo({ top: 0 });
    scrollArea.current?.focus();
  }

  function addPhotos(event: ChangeEvent<HTMLInputElement>) {
    const files = [...(event.target.files ?? [])];
    event.target.value = "";
    const added = files.slice(0, MAX_PHOTOS - photos.length).map((file) => {
      const url = URL.createObjectURL(file);
      photoUrls.current.add(url);
      return { id: nextId.current++, file, url, mask: 0, reading: null };
    });
    setPhotos((current) => [...current, ...added]);
    setError(files.length > added.length ? `사진은 한 번에 ${MAX_PHOTOS}장까지 올릴 수 있습니다.` : null);
  }

  function removePhoto(photo: Photo) {
    URL.revokeObjectURL(photo.url);
    photoUrls.current.delete(photo.url);
    setPhotos((current) => current.filter((item) => item.id !== photo.id));
  }

  async function readPhotos() {
    setError(null);
    try {
      const readings: Reading[] = [];
      for (const [index, photo] of photos.entries()) {
        setBusy(`${photos.length}장 중 ${index + 1}번째 읽는 중…`);
        const reading = photo.reading ?? await portfolioApi.parseHoldingsImage(await toMaskedJpeg(photo.file, photo.mask));
        readings.push(reading);
        setPhotos((current) => current.map((item) => (item.id === photo.id ? { ...item, reading } : item)));
      }
      const parsed = mergeParsed(readings.flatMap((reading) => reading.rows));
      const cash = readings.find((reading) => reading.cash != null)?.cash;
      if (parsed.length === 0 && cash == null) {
        setError("사진에서 보유 종목을 찾지 못했습니다. 종목·수량·평단이 보이는 잔고 화면인지 확인하세요.");
        return;
      }
      setRows(parsed.map((row) => toReviewRow(nextId.current++, row, instruments)));
      setCashText(cash?.toString() ?? "");
      goTo("review");
    } catch (readFailure) {
      setError(handleError(readError(readFailure)));
    } finally {
      setBusy(null);
    }
  }

  function updateRow(key: number, change: (row: ReviewRow) => ReviewRow) {
    setRows((current) => current.map((row) => (row.key === key ? change(row) : row)));
  }

  function addRow() {
    const key = nextId.current++;
    setRows((current) => [...current, { key, screenName: "", code: null, currency: null, quantity: "", avgPrice: "", currentPrice: null, stock: null }]);
  }

  function pickStock(key: number, stock: SearchStock) {
    updateRow(key, (row) => withStock(row, stock));
    setSearchingKey(null);
    setRegisteringKey(null);
  }

  async function compare() {
    if (!account) return;
    setBusy("비교하는 중…");
    setError(null);
    let registered = false;
    try {
      const ready: ReviewRow[] = [];
      for (const row of rows) {
        const stock = row.stock!;
        const id = await ensureRegistered(stock);
        registered ||= !stock.id;
        ready.push({ ...row, stock: { ...stock, id } });
      }
      setRows(ready);
      const result = await portfolioApi.previewHoldingsImport({
        accountId: account.id,
        rows: ready.map((row) => ({
          instrumentId: row.stock!.id!,
          quantity: parseNumber(row.quantity)!,
          avgPrice: parseNumber(row.avgPrice)!,
          currentPrice: row.currentPrice,
        })),
        complete,
      });
      setPreview(result);
      const marketOf = (id: number) =>
        (ready.find((row) => row.stock?.id === id)?.stock ?? instruments.find((instrument) => instrument.id === id))?.market;
      setLines(result.lines.map((line) => toDraft(line, marketOf(line.instrumentId) !== "KRX")));
      setCashChoice(result.firstImport ? "OPENING" : "");
      goTo("diff");
    } catch (compareFailure) {
      setError(handleError(compareFailure));
    } finally {
      if (registered) await onInstrumentsChanged();
      setBusy(null);
    }
  }

  function updateLine(instrumentId: number, change: Partial<DraftLine>) {
    setLines((current) => current.map((line) => (line.instrumentId === instrumentId ? { ...line, ...change } : line)));
  }

  const nameOf = (instrumentId: number) =>
    rows.find((row) => row.stock?.id === instrumentId)?.stock?.name
    ?? instruments.find((instrument) => instrument.id === instrumentId)?.name ?? `#${instrumentId}`;
  const currencyOf = (instrumentId: number) => {
    const stock = rows.find((row) => row.stock?.id === instrumentId)?.stock ?? instruments.find((instrument) => instrument.id === instrumentId);
    return stock?.market === "KRX" ? "원" : "USD";
  };

  const screenCash = parseNumber(cashText);
  const changed = lines.filter((line) => line.type != null);
  const unchanged = lines.filter((line) => line.type == null);
  const selected = changed.filter((line) => line.selected);
  const ledgerCashAfter = cashAfter(preview?.ledgerCash ?? 0, lines);
  const cashGap = screenCash == null ? 0 : Math.round(screenCash - ledgerCashAfter);
  // Editing a price can flip the gap from surplus to shortage; a choice made for the other sign no longer applies.
  const choiceFits = chosenCashType === "SKIP" || ["WITHDRAW", "FEE"].includes(chosenCashType) === cashGap < 0;
  const cashChoice = choiceFits ? chosenCashType : "";
  const cashRecorded = cashGap !== 0 && cashChoice !== "" && cashChoice !== "SKIP";
  const problems = rows.filter((row) => rowProblem(row)).length;
  const unpriced = selected.filter((line) => lineAmount(line) == null).length;
  const entryCount = selected.length + (cashRecorded ? 1 : 0);
  const canSave = entryCount > 0 && !!tradeDate && unpriced === 0 && (cashGap === 0 || cashChoice !== "");

  function chooseLineType(instrumentId: number, type: "BUY" | "OPENING") {
    updateLine(instrumentId, { type });
  }

  async function save() {
    if (!account || !preview) return;
    const blank = { accountId: account.id, tradeDate, instrumentId: null, quantity: null, price: null, fxRate: null, amount: null, fee: null, tax: null, memo: MEMO };
    const transactions: TransactionInput[] = selected.map((line) => ({
      ...blank,
      type: line.type!,
      instrumentId: line.instrumentId,
      quantity: line.quantity,
      price: parseNumber(line.priceText),
      fxRate: currencyOf(line.instrumentId) === "원" ? null : parseNumber(line.fxText),
      currency: line.usd && line.type !== "OPENING" ? "USD" : "KRW",
      memo: line.type === "OPENING" ? MEMO : `${MEMO} (가격·날짜 추정)`,
    }));
    if (cashRecorded) {
      const [type, instrumentId] = cashChoice.split(":");
      transactions.push({ ...blank, type: type as TransactionType, instrumentId: instrumentId ? Number(instrumentId) : null, amount: Math.abs(cashGap) });
    }
    setBusy("저장하는 중…");
    setError(null);
    try {
      const result = await portfolioApi.applyHoldingsImport({ accountId: account.id, ledgerVersion: preview.ledgerVersion, transactions });
      setSavedCount(result.saved);
      goTo("done");
      await onSaved();
    } catch (saveFailure) {
      setError(handleError(saveFailure));
    } finally {
      setBusy(null);
    }
  }

  let footer: ReactNode;
  if (step === "photos") {
    footer = (
      <>
        <ActionButton variant="ghost" disabled={!account || !!busy} onClick={() => { if (rows.length === 0) addRow(); goTo("review"); }}>
          {rows.length > 0 ? "확인으로" : "직접 입력"}
        </ActionButton>
        <ActionButton variant="primary" className="flex-1" disabled={!account || photos.length === 0 || !!busy} onClick={readPhotos}>
          {busy ?? (photos.length > 0 ? `사진 ${photos.length}장 읽기` : "사진을 선택하세요")}
        </ActionButton>
      </>
    );
  } else if (step === "review") {
    footer = (
      <>
        <ActionButton variant="ghost" disabled={!!busy} onClick={() => goTo("photos")}>이전</ActionButton>
        <ActionButton
          variant="primary"
          className="flex-1"
          disabled={!!busy || !account || problems > 0 || (rows.length === 0 && !complete && screenCash == null)}
          onClick={compare}
        >
          {busy ?? (problems > 0 ? `${problems}개 종목을 확인하세요` : "원장과 비교하기")}
        </ActionButton>
      </>
    );
  } else if (step === "diff") {
    footer = (
      <>
        <ActionButton variant="ghost" disabled={!!busy} onClick={() => goTo("review")}>이전</ActionButton>
        <ActionButton variant="primary" className="flex-1" disabled={!canSave || !!busy} onClick={save}>
          {busy ?? (unpriced > 0 ? `${unpriced}개 종목의 가격·환율을 입력하세요` : cashGap !== 0 && cashChoice === "" ? "예수금 차이를 골라 주세요" : entryCount > 0 ? `거래 ${entryCount}건 저장` : "저장할 거래가 없습니다")}
        </ActionButton>
      </>
    );
  } else {
    footer = <ActionButton variant="primary" className="flex-1" onClick={onClose}>닫기</ActionButton>;
  }

  return (
    <div className="animate-coach-backdrop sheet-viewport fixed inset-0 z-[60] flex items-end justify-center bg-black/60 backdrop-blur-[3px] sm:items-center sm:p-4" role="dialog" aria-modal="true" aria-labelledby="holdings-import-title">
      <div className="animate-sheet-or-modal flex h-[96dvh] w-full flex-col overflow-hidden rounded-t-3xl border border-white/[0.12] bg-surface-950 shadow-[0_24px_80px_-16px_rgba(0,0,0,0.9)] sm:h-auto sm:max-h-[min(90dvh,100%)] sm:max-w-2xl sm:rounded-2xl">
        <header className="shrink-0 border-b border-white/10 px-4 pb-3 pt-4 sm:px-6">
          <div className="flex items-center justify-between gap-3">
            <h2 id="holdings-import-title" className="text-base font-semibold text-zinc-50 sm:text-lg">캡처로 잔고 맞추기</h2>
            <button type="button" onClick={requestClose} disabled={!!busy} aria-label="닫기" className="-mr-2 flex h-11 w-11 items-center justify-center rounded-lg text-zinc-400 transition hover:bg-white/[0.07] hover:text-zinc-100 disabled:opacity-40">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.9" className="h-5 w-5" aria-hidden="true">
                <path strokeLinecap="round" strokeLinejoin="round" d="M6 18 18 6M6 6l12 12" />
              </svg>
            </button>
          </div>
          {step !== "done" ? (
            <ol className="mt-1 grid grid-cols-3 gap-2 text-xs">
              {steps.map((item, index) => {
                const reached = index <= steps.findIndex((candidate) => candidate.id === step);
                return (
                  <li key={item.id} aria-current={item.id === step ? "step" : undefined} className={cn("border-t-2 pt-1.5", reached ? "border-emerald-300 text-emerald-200" : "border-white/10 text-zinc-500")}>
                    {index + 1}. {item.label}
                  </li>
                );
              })}
            </ol>
          ) : null}
        </header>

        <div ref={scrollArea} tabIndex={-1} className="coach-scroll grid min-h-0 flex-1 content-start gap-4 overflow-y-auto overscroll-contain px-4 py-4 outline-none sm:px-6">
          <FormMessage error={error} />

          {step === "photos" ? (
            <>
              <Field label="어느 계좌의 화면인가요?">
                <SelectInput value={account?.id ?? ""} disabled={!!busy} onChange={(event) => setAccountId(event.target.value)}>
                  <option value="">선택</option>
                  {investmentAccounts.map((candidate) => (
                    <option key={candidate.id} value={candidate.id}>{candidate.name} ({accountTypeLabels[candidate.accountType]})</option>
                  ))}
                </SelectInput>
              </Field>
              {investmentAccounts.length === 0 ? <p className="text-sm text-amber-200">투자 계좌가 없습니다. 알림·설정 탭에서 계좌를 먼저 등록하세요.</p> : null}

              {photos.length < MAX_PHOTOS ? (
                <label className={cn("flex min-h-28 cursor-pointer flex-col items-center justify-center gap-1 rounded-xl border border-dashed border-cyan-200/35 bg-cyan-200/[0.05] p-4 text-center transition focus-within:border-cyan-200 hover:bg-cyan-200/[0.1]", busy && "pointer-events-none opacity-50")}>
                  <span className="text-sm font-semibold text-cyan-100">{photos.length > 0 ? "+ 사진 더 추가" : "잔고 화면 캡처 선택"}</span>
                  <span className="text-xs text-zinc-400">종목명·수량·평단이 보이는 화면, 최대 {MAX_PHOTOS}장</span>
                  <input type="file" accept="image/*" multiple className="sr-only" disabled={!!busy} onChange={addPhotos} />
                </label>
              ) : null}

              <p className="rounded-lg border border-amber-200/20 bg-amber-200/[0.06] px-3 py-2.5 text-xs leading-relaxed text-amber-100">
                사진은 글자를 읽기 위해 Google Gemini로 전송됩니다. 이름·계좌번호가 보이면 아래 막대로 가리거나 잘라낸 뒤 올리세요. 이 서버에는 사진을 저장하지 않습니다.
              </p>

              <ul className="grid gap-3 sm:grid-cols-2">
                {photos.map((photo, index) => (
                  <li key={photo.id} className="grid gap-3 rounded-xl border border-white/10 bg-white/[0.025] p-3">
                    <div className="flex items-center justify-between gap-2 text-sm text-zinc-300">
                      <span>{index + 1}번 사진{photo.reading ? " · 읽음" : ""}</span>
                      <ActionButton variant="ghost" className="text-rose-300" disabled={!!busy} aria-label={`${index + 1}번 사진 빼기`} onClick={() => removePhoto(photo)}>빼기</ActionButton>
                    </div>
                    <div className="flex justify-center">
                      <div className="relative">
                        <img src={photo.url} alt={`${index + 1}번 잔고 캡처`} className="block max-h-[45dvh] max-w-full rounded-md sm:max-h-80" />
                        <div className="absolute inset-x-0 top-0 bg-black" style={{ height: `${photo.mask}%` }} />
                      </div>
                    </div>
                    <label className="grid gap-1 text-xs text-zinc-400">
                      윗부분 가리기 {photo.mask}%
                      <input
                        type="range" min={0} max={60} value={photo.mask} disabled={!!busy}
                        className="h-11 w-full accent-emerald-300"
                        onChange={(event) => {
                          const mask = Number(event.target.value);
                          setPhotos((current) => current.map((item) => (item.id === photo.id ? { ...item, mask, reading: null } : item)));
                        }}
                      />
                    </label>
                  </li>
                ))}
              </ul>
            </>
          ) : null}

          {step === "review" ? (
            <>
              <p className="text-sm text-zinc-400">사진과 숫자가 같은지 확인하세요. 틀린 곳은 바로 고칠 수 있습니다.</p>
              <ul className="grid gap-3">
                {rows.map((row) => {
                  const problem = rowProblem(row);
                  const searching = searchingKey === row.key || !row.stock;
                  const label = row.stock?.name || row.screenName || "새 종목";
                  return (
                    <li key={row.key} className={cn("grid gap-3 rounded-xl border p-3.5", problem ? "border-amber-200/35 bg-amber-200/[0.04]" : "border-white/10 bg-white/[0.025]")}>
                      <div className="flex items-start justify-between gap-2">
                        <div className="min-w-0">
                          <p className="text-sm font-semibold text-zinc-50 [overflow-wrap:anywhere]">{label}</p>
                          <p className="text-xs text-zinc-500 [overflow-wrap:anywhere]">
                            {row.stock ? `${marketKey(row.stock)}${row.stock.id ? "" : " · 새로 등록됩니다"}` : "아직 연결된 종목이 없습니다"}
                            {row.stock && row.screenName && row.screenName !== row.stock.name ? ` · 사진: ${row.screenName}` : ""}
                          </p>
                        </div>
                        <div className="flex shrink-0">
                          {row.stock ? (
                            <ActionButton variant="ghost" className="px-2.5" disabled={!!busy} aria-label={`${label} 종목 변경`} onClick={() => setSearchingKey(searching ? null : row.key)}>
                              {searching ? "접기" : "변경"}
                            </ActionButton>
                          ) : null}
                          <ActionButton variant="ghost" className="px-2.5 text-rose-300" disabled={!!busy} aria-label={`${label} 빼기`} onClick={() => setRows((current) => current.filter((item) => item.key !== row.key))}>빼기</ActionButton>
                        </div>
                      </div>
                      {registeringKey === row.key ? (
                        <InstrumentsPanel
                          initial={instrumentDraft(row)}
                          onCancel={() => setRegisteringKey(null)}
                          onCreated={async (created) => {
                            await onInstrumentsChanged();
                            pickStock(row.key, { ...created, aliases: [] });
                          }}
                        />
                      ) : searching ? (
                        <StockSearch
                          instruments={instruments}
                          action="이 종목으로 연결"
                          initialQuery={row.stock ? "" : row.screenName}
                          disabled={!!busy}
                          onPick={(stock) => pickStock(row.key, stock)}
                          onManual={() => setRegisteringKey(row.key)}
                        />
                      ) : null}
                      <div className="grid grid-cols-2 gap-3">
                        <Field label="수량 (주)">
                          <NumberInput value={row.quantity} disabled={!!busy} onChange={(event) => updateRow(row.key, (current) => ({ ...current, quantity: event.target.value }))} />
                        </Field>
                        <Field label={`평단 (${row.stock && stockCurrency(row.stock) === "USD" ? "USD" : "원"})`}>
                          <NumberInput value={row.avgPrice} disabled={!!busy} onChange={(event) => updateRow(row.key, (current) => ({ ...current, avgPrice: event.target.value }))} />
                        </Field>
                      </div>
                      {row.stock && row.currency && row.currency !== stockCurrency(row.stock) ? (
                        <p className="text-xs text-amber-200">사진의 가격은 {row.currency === "KRW" ? "원화" : "달러"}입니다. 평단을 {stockCurrency(row.stock) === "USD" ? "달러" : "원"}로 입력하세요.</p>
                      ) : null}
                      {problem ? <p className="text-xs font-medium text-amber-200">{problem}</p> : null}
                    </li>
                  );
                })}
              </ul>
              <ActionButton disabled={!!busy} onClick={addRow}>+ 빠진 종목 추가</ActionButton>
              <Field label="예수금 (원, 선택)" hint="비워 두면 예수금은 비교하지 않습니다. 최근에 매매했다면 D+2 예수금을 넣으세요.">
                <NumberInput value={cashText} disabled={!!busy} onChange={(event) => setCashText(event.target.value)} />
              </Field>
              <label className="flex min-h-11 items-start gap-3 rounded-xl border border-white/10 p-3 text-sm text-zinc-300">
                <input type="checkbox" className="mt-0.5 h-5 w-5 shrink-0 accent-emerald-300" checked={complete} disabled={!!busy} onChange={(event) => setComplete(event.target.checked)} />
                <span>
                  이 계좌의 보유 종목이 모두 들어 있습니다
                  <span className="block text-xs text-zinc-500">선택하면 여기 없는 종목을 전량 매도 후보로 보여줍니다</span>
                </span>
              </label>
            </>
          ) : null}

          {step === "diff" && preview ? (
            <>
              {changed.length === 0 ? <p className="rounded-xl border border-emerald-300/20 bg-emerald-300/10 px-4 py-3 text-sm text-emerald-100">보유 수량이 원장과 모두 같습니다.</p> : (
                <Field
                  label="거래일"
                  hint={preview.firstImport
                    ? "첫 등록입니다. 투자를 시작한 무렵의 날짜를 넣으면 연환산 수익률이 더 정확합니다."
                    : "사진에는 거래일이 없어 오늘로 채웠습니다. 실제 날짜를 알면 바꾸세요."}
                >
                  <TextInput type="date" max={todayInSeoul()} value={tradeDate} disabled={!!busy} onChange={(event) => setTradeDate(event.target.value)} />
                </Field>
              )}
              <ul className="grid gap-3">
                {changed.map((line) => {
                  const name = nameOf(line.instrumentId);
                  const currency = currencyOf(line.instrumentId);
                  const amount = lineAmount(line);
                  return (
                    <li key={line.instrumentId} className={cn("grid gap-3 rounded-xl border p-3.5 transition", line.selected ? "border-emerald-300/30 bg-emerald-300/[0.04]" : "border-white/10 bg-white/[0.02]")}>
                      <label className="flex min-h-11 cursor-pointer items-start gap-3">
                        <input type="checkbox" className="mt-0.5 h-5 w-5 shrink-0 accent-emerald-300" checked={line.selected} disabled={!!busy} onChange={(event) => updateLine(line.instrumentId, { selected: event.target.checked })} />
                        <span className="min-w-0 flex-1">
                          <span className="block text-sm font-semibold text-zinc-50 [overflow-wrap:anywhere]">{name}</span>
                          <span className="block text-xs text-zinc-400">
                            {changeLabels[line.change]} · {formatNumber(line.ledgerQuantity, true)}주 → {formatNumber(line.screenQuantity, true)}주
                          </span>
                        </span>
                        <span className="shrink-0 text-right">
                          <span className="block text-sm font-semibold text-zinc-100">{transactionTypeLabels[line.type!]} {formatNumber(line.quantity, true)}주</span>
                          <span className="block font-mono text-xs tabular-nums text-zinc-400">{amount == null ? "입력 필요" : formatKrw(amount)}</span>
                        </span>
                      </label>
                      {line.selected ? (
                        <div className="grid grid-cols-2 gap-3">
                          <Field label={`${line.type === "OPENING" ? "평단" : "체결가"} (${currency})`}>
                            <NumberInput value={line.priceText} disabled={!!busy} onChange={(event) => updateLine(line.instrumentId, { priceText: event.target.value })} />
                          </Field>
                          {currency !== "원" ? (
                            <Field label="환율 (1달러당 원)">
                              <NumberInput value={line.fxText} disabled={!!busy} onChange={(event) => updateLine(line.instrumentId, { fxText: event.target.value })} />
                            </Field>
                          ) : null}
                          {currency !== "원" && line.type !== "OPENING" ? (
                            <Field label="주문 통화">
                              <SelectInput value={line.usd ? "USD" : "KRW"} disabled={!!busy} onChange={(event) => updateLine(line.instrumentId, { usd: event.target.value === "USD" })}>
                                <option value="USD">달러</option>
                                <option value="KRW">원화 (자동 환전)</option>
                              </SelectInput>
                            </Field>
                          ) : null}
                          {line.type !== "SELL" ? (
                            <Field label="기록 방식" hint={line.type === "BUY" ? "예수금에서 차감" : "예수금은 그대로"}>
                              <SelectInput value={line.type!} disabled={!!busy} onChange={(event) => chooseLineType(line.instrumentId, event.target.value as "BUY" | "OPENING")}>
                                <option value="BUY">매수</option>
                                <option value="OPENING">기초잔고</option>
                              </SelectInput>
                            </Field>
                          ) : null}
                        </div>
                      ) : null}
                      {line.note ? <p className="text-xs text-amber-200">{line.note}</p> : null}
                    </li>
                  );
                })}
              </ul>

              {unchanged.length > 0 ? (
                <details className="rounded-xl border border-white/10 px-3.5 text-sm text-zinc-400" open={unchanged.some((line) => line.note)}>
                  <summary className="flex min-h-11 cursor-pointer items-center">변화 없는 종목 {unchanged.length}개</summary>
                  <ul className="grid gap-2 pb-3">
                    {unchanged.map((line) => (
                      <li key={line.instrumentId}>
                        {nameOf(line.instrumentId)} · {formatNumber(line.screenQuantity, true)}주
                        {line.note ? <span className="block text-xs text-amber-200">{line.note}</span> : null}
                      </li>
                    ))}
                  </ul>
                </details>
              ) : null}

              <section className="grid gap-3 rounded-xl border border-white/10 p-3.5 text-sm" aria-label="예수금 비교">
                <div className="flex justify-between gap-3 text-zinc-400">
                  <span>위 거래를 반영한 원화 예수금</span>
                  <span className={cn("font-mono tabular-nums", ledgerCashAfter < 0 ? "text-amber-200" : "text-zinc-100")}>{formatKrw(ledgerCashAfter)}</span>
                </div>
                {screenCash == null ? (
                  ledgerCashAfter < 0 ? <p className="text-xs text-amber-200">원장 예수금이 마이너스가 됩니다. 기록하지 않은 입금이 있는지 확인하세요. 이전 단계에서 예수금을 넣으면 차이를 함께 맞출 수 있습니다.</p> : null
                ) : (
                  <>
                    <div className="flex justify-between gap-3 text-zinc-400">
                      <span>증권사 화면 예수금</span>
                      <span className="font-mono tabular-nums text-zinc-100">{formatKrw(screenCash)}</span>
                    </div>
                    {cashGap === 0 ? <p className="text-xs text-emerald-200">예수금도 일치합니다.</p> : (
                      <Field label={`차이 ${formatKrw(Math.abs(cashGap))}은 무엇인가요?`} hint="사진만으로는 입금인지 분배금인지 알 수 없습니다. 수익률 계산이 달라지므로 직접 골라 주세요.">
                        <SelectInput value={cashChoice} disabled={!!busy} onChange={(event) => setCashChoice(event.target.value)}>
                          <option value="">선택하세요</option>
                          {cashGap > 0 ? (
                            <>
                              {preview.firstImport ? <option value="OPENING">시작 예수금</option> : null}
                              <option value="DEPOSIT">내가 입금한 돈</option>
                              <option value="INTEREST">예탁금 이자</option>
                              {lines.filter((line) => line.change !== "MISSING").map((line) => (
                                <option key={line.instrumentId} value={`DIVIDEND:${line.instrumentId}`}>{nameOf(line.instrumentId)} 분배금·배당</option>
                              ))}
                            </>
                          ) : (
                            <>
                              <option value="WITHDRAW">내가 출금한 돈</option>
                              <option value="FEE">수수료</option>
                            </>
                          )}
                          <option value="SKIP">지금은 맞추지 않기</option>
                        </SelectInput>
                      </Field>
                    )}
                  </>
                )}
              </section>
            </>
          ) : null}

          {step === "done" ? (
            <div className="grid gap-2 py-10 text-center" role="status">
              <p className="text-lg font-semibold text-emerald-100">거래 {savedCount}건을 저장했습니다</p>
              <p className="text-sm text-zinc-400">다음 스냅샷(평일 18:00) 전까지 거래 내역에서 수정하거나 삭제할 수 있습니다.</p>
            </div>
          ) : null}
        </div>

        <footer className="flex shrink-0 gap-2 border-t border-white/10 bg-surface-950 px-4 pb-[max(0.75rem,env(safe-area-inset-bottom))] pt-3 sm:px-6" aria-live="polite">
          {footer}
        </footer>
      </div>
    </div>
  );
}
