import { useCallback, useEffect, useMemo, useState, type FormEvent } from "react";
import { usePortfolioErrorHandler, usePortfolioResource } from "../../hooks/usePortfolioResource";
import { ApiError } from "../../services/apiClient";
import { portfolioApi, type Currency, type Transaction, type TransactionInput, type TransactionType } from "../../services/portfolioApi";
import {
  accountTypeLabels,
  allowedTransactionTypes,
  formatKrw,
  formatNumber,
  formatUsd,
  parseNumber,
  todayInSeoul,
  transactionTypeLabels,
} from "./labels";
import { ActionButton, EmptyState, Field, FormMessage, NumberInput, Panel, SelectInput, TextInput } from "./fields";
import { CashMatchForm, ExchangeForm } from "./CashForms";
import { StockSearch } from "./StockSearch";
import { InstrumentsPanel } from "./InstrumentsPanel";
import { ensureRegistered, type SearchStock } from "./instrumentCatalog";
import { TransactionCsvPanel } from "./TransactionCsvPanel";
import { HoldingsImportSheet } from "./HoldingsImportSheet";

const loadAccounts = () => portfolioApi.getAccounts();
const loadInstruments = () => portfolioApi.getInstruments();
const PAGE_SIZE = 30;

type TxForm = {
  accountId: string;
  type: TransactionType | "";
  tradeDate: string;
  openingKind: "cash" | "position";
  instrumentId: string;
  quantity: string;
  price: string;
  fxRate: string;
  amount: string;
  fee: string;
  tax: string;
  memo: string;
  useLatestPrice: boolean;
  /** Empty: dollars for a US stock, won for the rest. */
  currency: Currency | "";
};

const MODES = [
  { id: "single", label: "거래" },
  { id: "transfer", label: "이체" },
  { id: "exchange", label: "환전" },
  { id: "match", label: "현금 맞추기" },
] as const;

const blankForm = (accountId = ""): TxForm => ({
  accountId,
  type: "",
  tradeDate: todayInSeoul(),
  openingKind: "position",
  instrumentId: "",
  quantity: "",
  price: "",
  fxRate: "",
  amount: "",
  fee: "",
  tax: "",
  memo: "",
  useLatestPrice: true,
  currency: "",
});

const settled = (transaction: Transaction) =>
  transaction.amountUsd == null ? formatKrw(transaction.amount) : formatUsd(transaction.amountUsd);

/** The two legs of an exchange sit in one account. */
const typeLabel = (transaction: Transaction, items: Transaction[]) =>
  transaction.transferGroupId && items.some((other) =>
    other.id !== transaction.id && other.transferGroupId === transaction.transferGroupId && other.accountId === transaction.accountId)
    ? "환전" : transactionTypeLabels[transaction.type];

const LOCK_HINT = "다음 스냅샷(평일 18:00)에 반영되어 잠겼습니다. 정정은 반대 거래(예: 매수↔매도, 입금↔출금)로 입력하세요.";

type TransactionsPanelProps = {
  initialAccountId: number | null;
  openComposerNonce?: number;
};

function typeBadgeClass(type: TransactionType) {
  if (type === "BUY" || type === "DEPOSIT" || type === "TRANSFER_IN" || type === "DIVIDEND" || type === "INTEREST") {
    return "border-emerald-300/25 bg-emerald-300/10 text-emerald-200";
  }
  if (type === "SELL" || type === "WITHDRAW" || type === "TRANSFER_OUT" || type === "LOAN_REPAY") {
    return "border-cyan-300/25 bg-cyan-300/10 text-cyan-200";
  }
  return "border-white/10 bg-white/[0.06] text-zinc-300";
}

export function TransactionsPanel({ initialAccountId, openComposerNonce = 0 }: TransactionsPanelProps) {
  const { data: accounts } = usePortfolioResource(loadAccounts);
  const { data: instruments, reload: reloadInstruments } = usePortfolioResource(loadInstruments);
  const handleError = usePortfolioErrorHandler();
  const [filterAccountId, setFilterAccountId] = useState<number | null>(initialAccountId);
  const [page, setPage] = useState(0);
  const loadTransactions = useCallback(
    () => portfolioApi.getTransactions({ accountId: filterAccountId ?? undefined, page, size: PAGE_SIZE }),
    [filterAccountId, page],
  );
  const { data: transactions, error: loadError, reload } = usePortfolioResource(loadTransactions);

  const [mode, setMode] = useState<(typeof MODES)[number]["id"]>("single");
  const [mobileComposerOpen, setMobileComposerOpen] = useState(openComposerNonce > 0);
  const [form, setForm] = useState<TxForm>(() => blankForm(initialAccountId ? String(initialAccountId) : ""));
  const [editingId, setEditingId] = useState<number | null>(null);
  const [keepEntering, setKeepEntering] = useState(false);
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [message, setMessage] = useState<{ error?: string; success?: string }>({});
  const [saving, setSaving] = useState(false);

  const [manualInstrument, setManualInstrument] = useState(false);
  const [addingInstrument, setAddingInstrument] = useState(false);
  const [importOpen, setImportOpen] = useState(false);

  async function pickInstrument(stock: SearchStock) {
    setAddingInstrument(true);
    try {
      const id = await ensureRegistered(stock);
      if (!stock.id) await reloadInstruments();
      update("instrumentId", String(id));
      setMessage({ success: stock.name + " 선택" });
    } catch (error) {
      setMessage({ error: handleError(error) });
    } finally {
      setAddingInstrument(false);
    }
  }

  const accountById = useMemo(() => new Map(accounts?.map((account) => [account.id, account]) ?? []), [accounts]);
  const instrumentById = useMemo(() => new Map(instruments?.map((instrument) => [instrument.id, instrument]) ?? []), [instruments]);

  const account = accountById.get(Number(form.accountId));
  const allowedTypes = account ? allowedTransactionTypes(account.accountType) : [];
  const type = form.type && allowedTypes.includes(form.type) ? form.type : (allowedTypes[0] ?? "");
  const positionEntry = type === "BUY" || type === "SELL" || type === "DIVIDEND" || (type === "OPENING" && form.openingKind === "position" && !!account?.investment);
  const priced = type === "BUY" || type === "SELL" || (type === "OPENING" && positionEntry);
  const instrument = instrumentById.get(Number(form.instrumentId));
  const foreign = !!instrument && instrument.tradingCurrency !== "KRW";

  const currencyChoice = !!account && account.accountType !== "LOAN" && (positionEntry ? foreign && type !== "OPENING" : true);
  const currency: Currency = currencyChoice ? form.currency || (positionEntry ? "USD" : "KRW") : "KRW";
  const usd = currency === "USD";
  const unit = usd ? "달러" : "원";

  const automaticOpening = !editingId && type === "OPENING" && positionEntry
    && form.tradeDate === todayInSeoul() && form.useLatestPrice;

  useEffect(() => {
    if (initialAccountId) {
      setFilterAccountId(initialAccountId);
      setForm((current) => ({ ...current, accountId: String(initialAccountId) }));
    }
  }, [initialAccountId]);

  useEffect(() => {
    if (openComposerNonce > 0) {
      setMobileComposerOpen(true);
    }
  }, [openComposerNonce]);

  function update<K extends keyof TxForm>(key: K, value: TxForm[K]) {
    setForm((current) => ({ ...current, [key]: value }));
  }

  function startEdit(transaction: Transaction) {
    setMode("single");
    setEditingId(transaction.id);
    setMobileComposerOpen(true);
    setFieldErrors({});
    setMessage({});
    const paidUsd = transaction.amountUsd != null;
    const charge = (won: number) => (won ? String(paidUsd ? Math.round((won / transaction.fxRate!) * 100) / 100 : won) : "");
    setForm({
      accountId: String(transaction.accountId),
      type: transaction.type,
      tradeDate: transaction.tradeDate,
      openingKind: transaction.instrumentId ? "position" : "cash",
      instrumentId: transaction.instrumentId ? String(transaction.instrumentId) : "",
      quantity: transaction.quantity?.toString() ?? "",
      price: transaction.price?.toString() ?? "",
      fxRate: transaction.fxRate && transaction.fxRate !== 1 ? transaction.fxRate.toString() : "",
      amount: (transaction.amountUsd ?? transaction.amount).toString(),
      fee: charge(transaction.fee),
      tax: charge(transaction.tax),
      memo: transaction.memo ?? "",
      useLatestPrice: false,
      currency: paidUsd ? "USD" : "KRW",
    });
    window.scrollTo({ top: 0, behavior: "smooth" });
  }

  function cancelEdit() {
    setEditingId(null);
    setForm(blankForm(form.accountId));
  }

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!account || !type) {
      setMessage({ error: "계좌와 거래 유형을 선택하세요." });
      return;
    }
    const input: TransactionInput = {
      accountId: account.id,
      type,
      tradeDate: form.tradeDate,
      instrumentId: positionEntry && form.instrumentId ? Number(form.instrumentId) : null,
      quantity: priced ? parseNumber(form.quantity) : null,
      price: priced && !automaticOpening ? parseNumber(form.price) : null,
      fxRate: (usd || (priced && foreign)) && !automaticOpening ? parseNumber(form.fxRate) : null,
      amount: automaticOpening ? null : parseNumber(form.amount),
      fee: automaticOpening ? null : parseNumber(form.fee),
      tax: automaticOpening ? null : parseNumber(form.tax),
      memo: form.memo || null,
      useLatestPrice: automaticOpening,
      currency,
    };

    setSaving(true);
    setFieldErrors({});
    try {
      const saved = editingId
        ? await portfolioApi.updateTransaction(editingId, input)
        : await portfolioApi.createTransaction(input);
      const what = instrument && positionEntry ? `${instrument.name} ` : "";
      setMessage({ success: `${saved.tradeDate} ${what}${transactionTypeLabels[saved.type]} ${settled(saved)} ${editingId ? "수정" : "저장"}` });
      setEditingId(null);
      setForm((current) =>
        keepEntering && !editingId
          ? { ...blankForm(current.accountId), type: current.type, tradeDate: current.tradeDate, openingKind: current.openingKind }
          : blankForm(current.accountId),
      );
      await reload();
    } catch (error) {
      setFieldErrors(error instanceof ApiError ? error.fieldErrors : {});
      setMessage({ error: handleError(error) });
    } finally {
      setSaving(false);
    }
  }

  async function handleDelete(transaction: Transaction) {
    const label = `${transaction.tradeDate} ${typeLabel(transaction, transactions?.items ?? [])} ${settled(transaction)}`;
    const pair = transaction.transferGroupId ? "\n짝이 되는 거래도 함께 삭제됩니다." : "";
    if (!window.confirm(`${label} 거래를 삭제할까요?${pair}`)) return;
    try {
      await portfolioApi.deleteTransaction(transaction.id);
      setMessage({ success: `${label} 삭제` });
      await reload();
    } catch (error) {
      setMessage({ error: handleError(error) });
    }
  }

  const accountOptions = accounts?.filter((candidate) => !candidate.closedAt) ?? [];
  const activeInstruments = instruments?.filter((candidate) => candidate.active) ?? [];
  const totalPages = transactions ? Math.max(1, Math.ceil(transactions.totalElements / PAGE_SIZE)) : 1;

  return (
    <div className="grid gap-4 sm:gap-6">
      <button
        type="button"
        onClick={() => setImportOpen(true)}
        className="flex min-h-16 items-center gap-3 rounded-xl border border-cyan-200/25 bg-cyan-200/[0.07] px-4 py-3 text-left transition hover:bg-cyan-200/[0.12] active:scale-[0.99]"
      >
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7" className="h-6 w-6 shrink-0 text-cyan-200" aria-hidden="true">
          <path strokeLinecap="round" strokeLinejoin="round" d="M4 8V6a2 2 0 0 1 2-2h2m8 0h2a2 2 0 0 1 2 2v2m0 8v2a2 2 0 0 1-2 2h-2m-8 0H6a2 2 0 0 1-2-2v-2M8 10h8M8 14h5" />
        </svg>
        <span className="min-w-0">
          <span className="block text-sm font-semibold text-zinc-50">증권사 캡처로 잔고 맞추기</span>
          <span className="block text-xs text-zinc-400">잔고 화면을 올리면 달라진 종목만 골라 거래로 기록합니다</span>
        </span>
      </button>
      {importOpen ? (
        <HoldingsImportSheet
          accounts={accounts ?? []}
          instruments={instruments ?? []}
          initialAccountId={filterAccountId}
          onInstrumentsChanged={reloadInstruments}
          onSaved={reload}
          onClose={() => setImportOpen(false)}
        />
      ) : null}

      {/* Mobile Quick Toggle Button (< md) so Transaction History is reachable immediately */}
      <div className="flex items-center gap-2 md:hidden">
        <button
          type="button"
          onClick={() => {
            if (editingId) cancelEdit();
            setMobileComposerOpen((v) => !v);
          }}
          className="flex min-h-11 flex-1 items-center justify-center gap-2 rounded-xl border border-emerald-300/35 bg-emerald-300/15 px-4 text-sm font-semibold text-emerald-100 transition active:scale-[0.99]"
        >
          <span>{mobileComposerOpen ? "거래 입력창 접기" : "+ 새 거래 · 이체 기록하기"}</span>
        </button>
      </div>

      <div className={mobileComposerOpen || editingId ? "block" : "hidden md:block"}>
      <Panel
        title={editingId ? "거래 수정" : "거래 입력"}
        description="매매·입출금이 생기면 한 건씩 기록하세요. 저장 즉시 수량과 잔액에 반영됩니다. 스냅샷(평일 18:00)에 반영되기 전에는 아래 내역에서 수정·삭제할 수 있습니다."
        actions={
          editingId ? null : (
            <div className="flex rounded-md border border-white/10 p-0.5 text-sm">
              {MODES.map((item) => (
                <button
                  key={item.id}
                  type="button"
                  aria-pressed={mode === item.id}
                  className={`whitespace-nowrap rounded px-2.5 py-1.5 sm:px-3 ${mode === item.id ? "bg-white/10 text-zinc-50" : "text-zinc-400"}`}
                  onClick={() => setMode(item.id)}
                >
                  {item.label}
                </button>
              ))}
            </div>
          )
        }
      >
        <div className="grid gap-4">
          <FormMessage error={message.error} success={message.success} />
          {manualInstrument && <InstrumentsPanel onCancel={() => setManualInstrument(false)} onCreated={async created => {
            await reloadInstruments();
            update("instrumentId", String(created.id));
            setManualInstrument(false);
          }} />}
          {mode === "transfer" && !editingId ? (
            <TransferForm accounts={accountOptions} onSaved={async (text) => { setMessage({ success: text }); await reload(); }} onError={(error) => setMessage({ error: handleError(error) })} />
          ) : mode === "exchange" && !editingId ? (
            <ExchangeForm accounts={accountOptions} onSaved={async (text) => { setMessage({ success: text }); await reload(); }} onError={(error) => setMessage({ error: handleError(error) })} />
          ) : mode === "match" && !editingId ? (
            <CashMatchForm accounts={accountOptions} onSaved={async (text) => { setMessage({ success: text }); await reload(); }} onError={(error) => setMessage({ error: handleError(error) })} />
          ) : (
            <form className="grid gap-4" onSubmit={handleSubmit}>
              <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
                <Field label="계좌">
                  <SelectInput required value={form.accountId} disabled={!!editingId} onChange={(event) => update("accountId", event.target.value)}>
                    <option value="">선택</option>
                    {accountOptions.map((candidate) => (
                      <option key={candidate.id} value={candidate.id}>
                        {candidate.name} ({accountTypeLabels[candidate.accountType]})
                      </option>
                    ))}
                  </SelectInput>
                </Field>
                <Field label="거래 유형">
                  <SelectInput value={type} disabled={!account || allowedTypes.length === 0} onChange={(event) => update("type", event.target.value as TransactionType)}>
                    {allowedTypes.map((value) => (
                      <option key={value} value={value}>
                        {transactionTypeLabels[value]}
                      </option>
                    ))}
                  </SelectInput>
                </Field>
                <Field label="거래일" error={fieldErrors.tradeDate}>
                  <TextInput type="date" required max={todayInSeoul()} value={form.tradeDate} onChange={(event) => update("tradeDate", event.target.value)} />
                </Field>
                {type === "OPENING" && account?.investment ? (
                  <Field label="기초잔고 종류">
                    <SelectInput value={form.openingKind} onChange={(event) => update("openingKind", event.target.value as TxForm["openingKind"])}>
                      <option value="position">보유 종목</option>
                      <option value="cash">예수금 (현금)</option>
                    </SelectInput>
                  </Field>
                ) : null}
              </div>

              {type === "OPENING" && positionEntry && !editingId && form.tradeDate === todayInSeoul() ? (
                <div className="rounded-md border border-white/10 p-3 text-sm text-zinc-300">
                  <label className="flex items-center gap-2">
                    <input type="checkbox" checked={form.useLatestPrice} onChange={(event) => update("useLatestPrice", event.target.checked)} />
                    최근 시세를 시작 기준가로 사용
                  </label>
                  <p className="mt-2 text-xs text-zinc-400">종목과 수량만 입력하면 저장된 최근 시세·환율을 사용합니다. 시세가 없으면 API로 조회합니다. 과거 매입 손익은 포함하지 않고 이 기준가 이후의 변화를 추적합니다. 직접 입력하려면 선택을 해제하세요.</p>
                </div>
              ) : null}

              {account?.accountType === "INSURANCE" ? (
                <p className="text-sm text-zinc-400">보험은 거래가 아니라 계좌 탭의 '해약환급금 입력'으로 기록합니다.</p>
              ) : null}
              {account?.accountType === "LOAN" ? (
                <p className="text-sm text-zinc-400">대출 시작 잔액은 '대출 실행'으로 입력하세요.</p>
              ) : null}

              {account && type ? (
                <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
                  {positionEntry && <StockSearch instruments={instruments ?? []} action="거래 종목 선택" disabled={addingInstrument || saving}
                    onPick={pickInstrument} onManual={() => setManualInstrument(true)} />}
                  {positionEntry ? (
                    <Field label="선택한 종목" className="sm:col-span-2">
                      <SelectInput required value={form.instrumentId} onChange={(event) => update("instrumentId", event.target.value)}>
                        <option value="">선택</option>
                        {activeInstruments.map((candidate) => (
                          <option key={candidate.id} value={candidate.id}>
                            {candidate.name} ({candidate.symbol})
                          </option>
                        ))}
                      </SelectInput>
                    </Field>
                  ) : null}
                  {currencyChoice ? (
                    <Field label={priced ? "주문 통화" : "통화"}>
                      <SelectInput value={currency} onChange={(event) => update("currency", event.target.value as Currency)}>
                        <option value="USD">달러</option>
                        <option value="KRW">{priced ? "원화로 주문 (증권사가 환전)" : "원화"}</option>
                      </SelectInput>
                    </Field>
                  ) : null}
                  {priced ? (
                    <>
                      <Field label="수량" error={fieldErrors.quantity}>
                        <NumberInput required value={form.quantity} onChange={(event) => update("quantity", event.target.value)} />
                      </Field>
                      {!automaticOpening ? <Field label={`${type === "OPENING" ? "평단 또는 시작 기준가" : "체결가"}${foreign ? ` (${instrument?.tradingCurrency})` : " (원)"}`} hint={type === "OPENING" ? "매입 평단을 모르면 오늘 가격으로 시작할 수 있습니다" : undefined} error={fieldErrors.price}>
                        <NumberInput required value={form.price} onChange={(event) => update("price", event.target.value)} />
                      </Field> : null}
                    </>
                  ) : null}
                  {(usd || (priced && foreign)) && !automaticOpening ? (
                    <Field
                      label={priced && type === "OPENING" ? "매입 평균 환율" : "환율 (선택)"}
                      hint={priced && type === "OPENING" ? "1달러당 원" : "비우면 그날 환율"}
                      error={fieldErrors.fxRate}
                    >
                      <NumberInput required={priced && type === "OPENING"} value={form.fxRate} placeholder="1,380" onChange={(event) => update("fxRate", event.target.value)} />
                    </Field>
                  ) : null}
                  {type === "BUY" || type === "SELL" ? (
                    <Field label={`수수료 (${unit})`} error={fieldErrors.fee}>
                      <NumberInput value={form.fee} placeholder="0" onChange={(event) => update("fee", event.target.value)} />
                    </Field>
                  ) : null}
                  {type === "SELL" || type === "DIVIDEND" ? (
                    <Field label={type === "DIVIDEND" ? `원천징수 세액 (${unit})` : `세금 (${unit})`} error={fieldErrors.tax}>
                      <NumberInput value={form.tax} placeholder="0" onChange={(event) => update("tax", event.target.value)} />
                    </Field>
                  ) : null}
                  {!automaticOpening ? <Field
                    label={priced ? `정산금액 (${unit}, 선택)` : type === "DIVIDEND" ? `입금액 (세후, ${unit})` : `금액 (${unit})`}
                    hint={priced ? "비우면 서버에서 수량·가격·환율로 계산합니다. 증권사 정산금액이 있으면 입력하세요" : undefined}
                    error={fieldErrors.amount}
                  >
                    <NumberInput required={!priced} value={form.amount} onChange={(event) => update("amount", event.target.value)} />
                  </Field> : null}
                  <Field label={type === "BUY" ? "왜 샀나요? (메모)" : "메모"} className="sm:col-span-2">
                    <TextInput value={form.memo} maxLength={automaticOpening ? 480 : 500} onChange={(event) => update("memo", event.target.value)} />
                  </Field>
                </div>
              ) : null}

              <div className="flex flex-wrap items-center gap-3">
                <ActionButton type="submit" variant="primary" disabled={saving || addingInstrument || manualInstrument || !account || !type}>
                  {saving ? "저장 중…" : editingId ? "수정 저장" : "저장"}
                </ActionButton>
                {editingId ? (
                  <ActionButton variant="ghost" onClick={cancelEdit}>
                    취소
                  </ActionButton>
                ) : (
                  <label className="flex items-center gap-2 text-sm text-zinc-400">
                    <input type="checkbox" checked={keepEntering} onChange={(event) => setKeepEntering(event.target.checked)} />
                    저장 후 같은 계좌·유형·날짜로 계속 입력
                  </label>
                )}
              </div>
            </form>
          )}
        </div>
      </Panel>
      </div>

      <details className="rounded-xl border border-white/10 bg-surface-900/50 md:hidden">
        <summary className="cursor-pointer px-4 py-3 text-sm font-medium text-zinc-300">CSV 파일 일괄 가져오기</summary>
        <div className="border-t border-white/10 p-3">
          <TransactionCsvPanel accounts={accounts ?? []} instruments={instruments ?? []} onImported={reload} />
        </div>
      </details>

      <div className="hidden md:block">
        <TransactionCsvPanel accounts={accounts ?? []} instruments={instruments ?? []} onImported={reload} />
      </div>

      <Panel
        title="거래 내역"
        actions={
          <SelectInput
            className="w-full sm:w-auto"
            value={filterAccountId ?? ""}
            onChange={(event) => {
              setFilterAccountId(event.target.value ? Number(event.target.value) : null);
              setPage(0);
            }}
          >
            <option value="">전체 계좌</option>
            {accounts?.map((candidate) => (
              <option key={candidate.id} value={candidate.id}>
                {candidate.name}
              </option>
            ))}
          </SelectInput>
        }
      >
        <FormMessage error={loadError} />
        {transactions && transactions.items.length === 0 ? <EmptyState>거래가 없습니다.</EmptyState> : null}
        {transactions && transactions.items.length > 0 ? (
          <>
            {/* Mobile Transaction Feed Cards (< md) */}
            <div className="grid gap-2.5 md:hidden">
              {transactions.items.map((transaction) => {
                const accName = accountById.get(transaction.accountId)?.name ?? `#${transaction.accountId}`;
                const instName = transaction.instrumentId ? instrumentById.get(transaction.instrumentId)?.name ?? `#${transaction.instrumentId}` : null;
                return (
                  <div key={transaction.id} className="grid gap-2 rounded-xl border border-white/[0.08] bg-white/[0.025] p-3.5">
                    <div className="flex items-start justify-between gap-3">
                      <div className="min-w-0">
                        <div className="flex flex-wrap items-center gap-1.5">
                          <span className={`rounded-md border px-1.5 py-0.5 text-[11px] font-medium ${typeBadgeClass(transaction.type)}`}>
                            {typeLabel(transaction, transactions.items)}
                          </span>
                          <span className="truncate text-sm font-semibold text-zinc-100">{instName ?? accName}</span>
                        </div>
                        <p className="mt-1 text-[11px] text-zinc-400">
                          <span className="font-mono">{transaction.tradeDate}</span>
                          {" · "}
                          {accName}
                          {transaction.quantity != null ? (
                            <span className="font-mono">
                              {" · "}
                              {formatNumber(transaction.quantity)}주
                              {transaction.price != null ? ` × ${formatNumber(transaction.price)}` : ""}
                            </span>
                          ) : null}
                        </p>
                      </div>
                      <span className="shrink-0 text-right font-mono text-sm font-semibold tabular-nums text-zinc-50">
                        {settled(transaction)}
                        {transaction.amountUsd != null ? <span className="block text-xs font-normal text-zinc-500">≈ {formatKrw(transaction.amount)}</span> : null}
                      </span>
                    </div>

                    {transaction.memo ? <p className="text-xs text-zinc-400">{transaction.memo}</p> : null}

                    <div className="flex items-center justify-end gap-2 border-t border-white/[0.06] pt-2">
                      {transaction.editable ? (
                        <>
                          {transaction.transferGroupId ? null : (
                            <button
                              type="button"
                              onClick={() => startEdit(transaction)}
                              className="rounded-md border border-white/10 px-2.5 py-1 text-xs text-zinc-300 hover:bg-white/[0.06]"
                            >
                              수정
                            </button>
                          )}
                          <button
                            type="button"
                            onClick={() => handleDelete(transaction)}
                            className="rounded-md border border-rose-300/20 px-2.5 py-1 text-xs text-rose-300 hover:bg-rose-400/10"
                          >
                            삭제
                          </button>
                        </>
                      ) : (
                        <span className="text-[11px] text-zinc-500" title={LOCK_HINT}>
                          스냅샷 반영 잠김
                        </span>
                      )}
                    </div>
                  </div>
                );
              })}
            </div>

            {/* Desktop 8-Column Table (>= md) */}
            <div className="hidden overflow-x-auto md:block">
              <table className="w-full min-w-[720px] text-left text-sm">
                <thead className="text-xs text-zinc-500">
                  <tr className="border-b border-white/10">
                    <th className="py-2 pr-3 font-medium">거래일</th>
                    <th className="py-2 pr-3 font-medium">계좌</th>
                    <th className="py-2 pr-3 font-medium">유형</th>
                    <th className="py-2 pr-3 font-medium">종목</th>
                    <th className="py-2 pr-3 text-right font-medium">수량</th>
                    <th className="py-2 pr-3 text-right font-medium">단가</th>
                    <th className="py-2 pr-3 text-right font-medium">금액</th>
                    <th className="py-2 font-medium" />
                  </tr>
                </thead>
                <tbody>
                  {transactions.items.map((transaction) => (
                    <tr key={transaction.id} className="border-b border-white/5 align-top">
                      <td className="py-2 pr-3 font-mono text-zinc-300">{transaction.tradeDate}</td>
                      <td className="py-2 pr-3 text-zinc-300">{accountById.get(transaction.accountId)?.name ?? `#${transaction.accountId}`}</td>
                      <td className="py-2 pr-3 text-zinc-100">{typeLabel(transaction, transactions.items)}</td>
                      <td className="py-2 pr-3 text-zinc-300">
                        {transaction.instrumentId ? instrumentById.get(transaction.instrumentId)?.name ?? `#${transaction.instrumentId}` : ""}
                        {transaction.memo ? <span className="block text-xs text-zinc-500">{transaction.memo}</span> : null}
                      </td>
                      <td className="py-2 pr-3 text-right font-mono tabular-nums">{transaction.quantity != null ? formatNumber(transaction.quantity) : ""}</td>
                      <td className="py-2 pr-3 text-right font-mono tabular-nums">{transaction.price != null ? formatNumber(transaction.price) : ""}</td>
                      <td className="py-2 pr-3 text-right font-mono tabular-nums text-zinc-100">
                        {settled(transaction)}
                        {transaction.amountUsd != null ? <span className="block text-xs text-zinc-500">≈ {formatKrw(transaction.amount)}</span> : null}
                      </td>
                      <td className="py-2 text-right">
                        {transaction.editable ? (
                          <div className="flex justify-end gap-1">
                            {transaction.transferGroupId ? null : (
                              <ActionButton variant="ghost" className="min-h-8 px-2" onClick={() => startEdit(transaction)}>
                                수정
                              </ActionButton>
                            )}
                            <ActionButton variant="ghost" className="min-h-8 px-2 text-rose-300" onClick={() => handleDelete(transaction)}>
                              삭제
                            </ActionButton>
                          </div>
                        ) : (
                          <span className="cursor-help text-xs text-zinc-500" title={LOCK_HINT}>
                            잠김
                          </span>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </>
        ) : null}
        {totalPages > 1 ? (
          <div className="mt-4 flex items-center justify-end gap-2 text-sm text-zinc-400">
            <ActionButton variant="ghost" disabled={page === 0} onClick={() => setPage(page - 1)}>
              이전
            </ActionButton>
            {page + 1} / {totalPages}
            <ActionButton variant="ghost" disabled={page + 1 >= totalPages} onClick={() => setPage(page + 1)}>
              다음
            </ActionButton>
          </div>
        ) : null}
      </Panel>
    </div>
  );
}

type TransferFormProps = {
  accounts: { id: number; name: string; accountType: string }[];
  onSaved: (message: string) => Promise<void>;
  onError: (error: unknown) => void;
};

function TransferForm({ accounts, onSaved, onError }: TransferFormProps) {
  const transferable = accounts.filter((account) => account.accountType !== "LOAN" && account.accountType !== "INSURANCE");
  const [fromId, setFromId] = useState("");
  const [toId, setToId] = useState("");
  const [date, setDate] = useState(todayInSeoul());
  const [amount, setAmount] = useState("");
  const [currency, setCurrency] = useState<Currency>("KRW");
  const [rate, setRate] = useState("");
  const [memo, setMemo] = useState("");
  const usd = currency === "USD";

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const value = parseNumber(amount);
    if (value == null) return;
    try {
      await portfolioApi.createTransfer({ fromAccountId: Number(fromId), toAccountId: Number(toId), tradeDate: date, amount: value, memo: memo || null, currency, fxRate: usd ? parseNumber(rate) : null });
      setAmount("");
      setRate("");
      setMemo("");
      await onSaved(`${date} 이체 ${usd ? formatUsd(value) : formatKrw(value)} 저장`);
    } catch (error) {
      onError(error);
    }
  }

  return (
    <form className="grid gap-4" onSubmit={handleSubmit}>
      <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
        <Field label="출금 계좌">
          <SelectInput required value={fromId} onChange={(event) => setFromId(event.target.value)}>
            <option value="">선택</option>
            {transferable.map((account) => (
              <option key={account.id} value={account.id}>
                {account.name}
              </option>
            ))}
          </SelectInput>
        </Field>
        <Field label="입금 계좌">
          <SelectInput required value={toId} onChange={(event) => setToId(event.target.value)}>
            <option value="">선택</option>
            {transferable
              .filter((account) => String(account.id) !== fromId)
              .map((account) => (
                <option key={account.id} value={account.id}>
                  {account.name}
                </option>
              ))}
          </SelectInput>
        </Field>
        <Field label="이체일">
          <TextInput type="date" required max={todayInSeoul()} value={date} onChange={(event) => setDate(event.target.value)} />
        </Field>
        <Field label="통화">
          <SelectInput value={currency} onChange={(event) => setCurrency(event.target.value as Currency)}>
            <option value="KRW">원화</option>
            <option value="USD">달러</option>
          </SelectInput>
        </Field>
        <Field label={usd ? "금액 (달러)" : "금액 (원)"}>
          <NumberInput required value={amount} onChange={(event) => setAmount(event.target.value)} />
        </Field>
        {usd ? (
          <Field label="환율 (선택)" hint="비우면 그날 환율">
            <NumberInput value={rate} placeholder="1,380" onChange={(event) => setRate(event.target.value)} />
          </Field>
        ) : null}
        <Field label="메모" className="sm:col-span-2 lg:col-span-4">
          <TextInput value={memo} maxLength={500} placeholder="예: 급여통장 → ISA 납입" onChange={(event) => setMemo(event.target.value)} />
        </Field>
      </div>
      <div>
        <ActionButton type="submit" variant="primary">
          이체 저장
        </ActionButton>
      </div>
    </form>
  );
}
