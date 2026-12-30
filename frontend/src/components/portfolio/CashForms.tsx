import { useState, type FormEvent } from "react";
import { usePortfolioResource } from "../../hooks/usePortfolioResource";
import { portfolioApi, type TransactionType } from "../../services/portfolioApi";
import { ActionButton, Field, FormMessage, NumberInput, SelectInput, TextInput } from "./fields";
import { formatKrw, formatUsd, parseNumber, todayInSeoul } from "./labels";

type CashFormProps = {
  accounts: { id: number; name: string; accountType: string }[];
  onSaved: (message: string) => Promise<void>;
  onError: (error: unknown) => void;
};

const loadBalances = () => portfolioApi.getLedgerBalances();

function AccountSelect({ accounts, value, onChange }: { accounts: CashFormProps["accounts"]; value: string; onChange: (id: string) => void }) {
  return (
    <SelectInput required value={value} onChange={(event) => onChange(event.target.value)}>
      <option value="">선택</option>
      {accounts
        .filter((account) => account.accountType !== "LOAN" && account.accountType !== "INSURANCE")
        .map((account) => <option key={account.id} value={account.id}>{account.name}</option>)}
    </SelectInput>
  );
}

export function ExchangeForm({ accounts, onSaved, onError }: CashFormProps) {
  const [accountId, setAccountId] = useState("");
  const [toUsd, setToUsd] = useState(true);
  const [date, setDate] = useState(todayInSeoul());
  const [dollars, setDollars] = useState("");
  const [won, setWon] = useState("");
  const [memo, setMemo] = useState("");
  const [saving, setSaving] = useState(false);

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const amountUsd = parseNumber(dollars);
    if (amountUsd == null) return;
    setSaving(true);
    try {
      const [leg] = await portfolioApi.createExchange({
        accountId: Number(accountId), tradeDate: date, toUsd, amountUsd, amountKrw: parseNumber(won), memo: memo || null,
      });
      setDollars("");
      setWon("");
      setMemo("");
      const [from, to] = toUsd ? [formatKrw(leg.amount), formatUsd(amountUsd)] : [formatUsd(amountUsd), formatKrw(leg.amount)];
      await onSaved(`${date} 환전 ${from} → ${to} 저장`);
    } catch (error) {
      onError(error);
    } finally {
      setSaving(false);
    }
  }

  return (
    <form className="grid gap-4" onSubmit={handleSubmit}>
      <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
        <Field label="계좌">
          <AccountSelect accounts={accounts} value={accountId} onChange={setAccountId} />
        </Field>
        <Field label="방향">
          <SelectInput value={toUsd ? "USD" : "KRW"} onChange={(event) => setToUsd(event.target.value === "USD")}>
            <option value="USD">원화 → 달러</option>
            <option value="KRW">달러 → 원화</option>
          </SelectInput>
        </Field>
        <Field label="환전일">
          <TextInput type="date" required max={todayInSeoul()} value={date} onChange={(event) => setDate(event.target.value)} />
        </Field>
        <Field label="달러 금액">
          <NumberInput required value={dollars} onChange={(event) => setDollars(event.target.value)} />
        </Field>
        <Field label="원화 금액 (선택)" hint="비우면 그날 기준환율">
          <NumberInput value={won} onChange={(event) => setWon(event.target.value)} />
        </Field>
        <Field label="메모" className="sm:col-span-2 lg:col-span-3">
          <TextInput value={memo} maxLength={500} onChange={(event) => setMemo(event.target.value)} />
        </Field>
      </div>
      <div>
        <ActionButton type="submit" variant="primary" disabled={saving}>환전 저장</ActionButton>
      </div>
    </form>
  );
}

/** Turns the difference from the broker app into entries: dollars by an exchange, the rest by what the owner says it was. */
export function CashMatchForm({ accounts, onSaved, onError }: CashFormProps) {
  const { data, error, reload } = usePortfolioResource(loadBalances);
  const [accountId, setAccountId] = useState("");
  const [wonText, setWonText] = useState("");
  const [dollarText, setDollarText] = useState("");
  const [chosenReason, setReason] = useState<TransactionType | "">("");
  const [saving, setSaving] = useState(false);

  const ledger = data?.balances.find((balance) => String(balance.accountId) === accountId);
  const ledgerWon = ledger?.cashKrw ?? 0;
  const ledgerUsd = ledger?.cashUsd ?? 0;
  const realWon = parseNumber(wonText);
  const realUsd = parseNumber(dollarText);
  const usdGap = realUsd == null ? 0 : Math.round((realUsd - ledgerUsd) * 100) / 100;
  const exchangeWon = Math.round(Math.abs(usdGap) * (data?.usdRate ?? 0));
  const wonGap = realWon == null ? 0 : Math.round(realWon - (ledgerWon - Math.sign(usdGap) * exchangeWon));
  const reasons: { type: TransactionType; label: string }[] = wonGap > 0
    ? [{ type: "DEPOSIT", label: "내가 입금한 돈" }, { type: "INTEREST", label: "이자" }]
    : [{ type: "WITHDRAW", label: "내가 출금한 돈" }, { type: "FEE", label: "수수료" }, { type: "TAX", label: "세금" }];
  const reason = reasons.find((item) => item.type === chosenReason)?.type;
  const noRate = usdGap !== 0 && !data?.usdRate;
  const same = usdGap === 0 && wonGap === 0;

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const base = { accountId: Number(accountId), tradeDate: todayInSeoul(), memo: "현금 맞추기" };
    setSaving(true);
    try {
      if (usdGap !== 0) {
        await portfolioApi.createExchange({ ...base, toUsd: usdGap > 0, amountUsd: Math.abs(usdGap), amountKrw: exchangeWon });
      }
      if (wonGap !== 0 && reason) {
        await portfolioApi.createTransaction({
          ...base, type: reason, amount: Math.abs(wonGap), instrumentId: null, quantity: null, price: null, fxRate: null, fee: null, tax: null,
        });
      }
      setWonText("");
      setDollarText("");
      await onSaved("현금을 맞췄습니다");
    } catch (failure) {
      onError(failure);
    } finally {
      // Also after a failure: the exchange may already be saved.
      await reload();
      setSaving(false);
    }
  }

  return (
    <form className="grid gap-4" onSubmit={handleSubmit}>
      <FormMessage error={error} />
      <div className="grid gap-4 sm:grid-cols-3">
        <Field label="계좌">
          <AccountSelect accounts={accounts} value={accountId} onChange={setAccountId} />
        </Field>
        <Field label="증권사 앱의 원화" hint={ledger ? `지금 기록 ${formatKrw(ledgerWon)}` : undefined}>
          <NumberInput value={wonText} disabled={!ledger} onChange={(event) => setWonText(event.target.value)} />
        </Field>
        <Field label="증권사 앱의 달러" hint={ledger ? `지금 기록 ${formatUsd(ledgerUsd)}` : undefined}>
          <NumberInput value={dollarText} disabled={!ledger} onChange={(event) => setDollarText(event.target.value)} />
        </Field>
      </div>
      {ledger && (realWon != null || realUsd != null) ? (
        <div className="grid gap-3 rounded-xl border border-white/10 p-3.5 text-sm text-zinc-300">
          {same ? <p className="text-emerald-200">기록과 같습니다.</p> : null}
          {noRate ? <p className="text-amber-200">저장된 환율이 없습니다. 대시보드에서 시세 갱신을 먼저 누르세요.</p> : null}
          {usdGap !== 0 && !noRate ? (
            <p>
              환전으로 기록: {usdGap > 0 ? `${formatKrw(exchangeWon)} → ${formatUsd(usdGap)}` : `${formatUsd(-usdGap)} → ${formatKrw(exchangeWon)}`}
            </p>
          ) : null}
          {wonGap !== 0 && !noRate ? (
            <Field
              label={`남은 원화 차이 ${wonGap > 0 ? "+" : ""}${formatKrw(wonGap)}`}
              hint="입금·출금은 번 돈에서 빠지고, 이자·수수료·세금은 번 돈에 들어갑니다"
            >
              <SelectInput required value={reason ?? ""} onChange={(event) => setReason(event.target.value as TransactionType)}>
                <option value="">무엇이었는지 선택</option>
                {reasons.map((item) => <option key={item.type} value={item.type}>{item.label}</option>)}
              </SelectInput>
            </Field>
          ) : null}
        </div>
      ) : null}
      <div>
        <ActionButton type="submit" variant="primary" disabled={saving || !ledger || noRate || same}>
          {saving ? "저장 중…" : "맞추기"}
        </ActionButton>
      </div>
    </form>
  );
}
