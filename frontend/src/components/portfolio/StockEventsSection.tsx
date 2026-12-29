import { useCallback, useState, type FormEvent } from "react";
import { usePortfolioErrorHandler, usePortfolioResource } from "../../hooks/usePortfolioResource";
import { portfolioApi, type ReminderSettings, type StockEvent, type StockEventInput, type StockFiling } from "../../services/portfolioApi";
import { cn } from "../../utils/cn";
import { ActionButton, Field, FormMessage, TextArea, TextInput } from "./fields";
import { byDate, daysLeft, eventDates, eventStatus, sourceText, toInput } from "./stockEvents";

const blankEvent: StockEventInput = {
  title: "",
  dateFrom: null,
  dateTo: null,
  confirmed: false,
  checklist: null,
  muted: false,
  done: false,
};

/** automatic: the title belongs to the server, so only date and checklist can be corrected. */
function EventFields({ value, automatic = false, onChange }: { value: StockEventInput; automatic?: boolean; onChange: (value: StockEventInput) => void }) {
  return (
    <div className="grid gap-3">
      {automatic ? null : (
        <Field label="제목">
          <TextInput required maxLength={200} value={value.title} onChange={(event) => onChange({ ...value, title: event.target.value })} />
        </Field>
      )}
      <div className="grid gap-3 sm:grid-cols-2">
        <Field label="날짜" hint={automatic ? "비우면 다시 자동으로 찾습니다" : "비우면 수시 확인 항목이 됩니다"}>
          <TextInput
            type="date"
            value={value.dateFrom ?? ""}
            onChange={(event) =>
              onChange({ ...value, dateFrom: event.target.value || null, dateTo: event.target.value ? value.dateTo : null, confirmed: event.target.value ? value.confirmed : false })
            }
          />
        </Field>
        <Field label="끝나는 날짜 (기간일 때만)">
          <TextInput
            type="date"
            disabled={!value.dateFrom}
            min={value.dateFrom ?? undefined}
            value={value.dateTo ?? ""}
            onChange={(event) => onChange({ ...value, dateTo: event.target.value || null })}
          />
        </Field>
      </div>
      <label className="flex min-h-9 items-center gap-2 text-sm text-zinc-300">
        <input
          type="checkbox"
          className="h-4 w-4"
          disabled={!value.dateFrom}
          checked={value.confirmed}
          onChange={(event) => onChange({ ...value, confirmed: event.target.checked })}
        />
        확정된 날짜입니다
      </label>
      <Field label="확인할 내용" hint="한 줄에 하나씩 적으세요">
        <TextArea rows={4} maxLength={4000} value={value.checklist ?? ""} onChange={(event) => onChange({ ...value, checklist: event.target.value || null })} />
      </Field>
    </div>
  );
}

function EventItem({ event, onSaved }: { event: StockEvent; onSaved: () => Promise<void> }) {
  const handleError = usePortfolioErrorHandler();
  const [draft, setDraft] = useState<StockEventInput | null>(null);
  const [confirmDelete, setConfirmDelete] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const status = eventStatus[event.status];
  const left = daysLeft(event);
  const lines = event.checklist?.split("\n").filter((line) => line.trim()) ?? [];

  async function run(action: () => Promise<void>) {
    setSaving(true);
    setError(null);
    try {
      await action();
      await onSaved();
      setDraft(null);
    } catch (caught) {
      setError(handleError(caught));
    } finally {
      setSaving(false);
    }
  }
  const save = (change: Partial<StockEventInput>) => run(() => portfolioApi.updateStockEvent(event.id, { ...toInput(event), ...change }));

  function toggleLine(index: number) {
    const next = lines.map((line, i) => (i !== index ? line : line.startsWith("[x] ") ? line.slice(4) : `[x] ${line}`));
    void save({ checklist: next.join("\n") });
  }

  return (
    <li className="grid gap-2 py-3">
      <div className="flex flex-wrap items-baseline gap-x-2 gap-y-1">
        <span className="font-mono text-xs tabular-nums text-zinc-400">
          {event.status === "UNKNOWN" ? "날짜 찾는 중" : eventDates(event)}
        </span>
        {left ? <span className="font-mono text-xs text-amber-200">{left}</span> : null}
        <span className={cn("rounded border px-1.5 py-0.5 text-[11px]", status.className)}>
          {event.type === "CUSTOM" && !event.dateFrom && event.status !== "DONE" ? "점검" : status.text}
        </span>
        {event.muted ? <span className="text-[11px] text-zinc-500">알림 꺼짐</span> : null}
        <span className="w-full text-sm text-zinc-100 [overflow-wrap:anywhere]">{event.title}</span>
      </div>
      {lines.length > 0 && !draft ? (
        <ul className="grid gap-0.5">
          {lines.map((line, index) => {
            const checked = line.startsWith("[x] ");
            return (
              <li key={index}>
                <label className={cn("flex min-h-8 items-start gap-2 py-1 text-xs [overflow-wrap:anywhere]", checked ? "text-zinc-500 line-through" : "text-zinc-300")}>
                  <input type="checkbox" className="mt-0.5 h-4 w-4 shrink-0" checked={checked} disabled={saving} onChange={() => toggleLine(index)} />
                  {checked ? line.slice(4) : line}
                </label>
              </li>
            );
          })}
        </ul>
      ) : null}
      {event.source && !draft ? (
        <p className="text-[11px] text-zinc-500">
          출처:{" "}
          {event.sourceUrl ? (
            <a href={event.sourceUrl} target="_blank" rel="noreferrer" className="underline hover:text-zinc-300">
              {event.source}
            </a>
          ) : (
            event.source
          )}
        </p>
      ) : null}
      {draft ? (
        <form
          className="grid gap-3 rounded-lg border border-white/10 p-3"
          onSubmit={(submit) => {
            submit.preventDefault();
            void run(() => portfolioApi.updateStockEvent(event.id, draft));
          }}
        >
          <EventFields value={draft} automatic={event.automatic} onChange={setDraft} />
          <div className="flex gap-2">
            <ActionButton type="submit" variant="primary" disabled={saving}>
              저장
            </ActionButton>
            <ActionButton disabled={saving} onClick={() => setDraft(null)}>
              취소
            </ActionButton>
          </div>
        </form>
      ) : (
        <div className="-ml-2 flex flex-wrap text-xs">
          <TextButton disabled={saving} onClick={() => setDraft(toInput(event))}>
            수정
          </TextButton>
          {event.status === "DONE" && !event.automatic ? (
            <TextButton disabled={saving} onClick={() => void save({ done: false })}>
              되돌리기
            </TextButton>
          ) : null}
          {event.status !== "DONE" ? (
            <>
              {event.status === "UNKNOWN" ? null : (
                <TextButton disabled={saving} onClick={() => void save({ done: true })}>
                  완료
                </TextButton>
              )}
              <TextButton disabled={saving} onClick={() => void save({ muted: !event.muted })}>
                {event.muted ? "알림 켜기" : "알림 끄기"}
              </TextButton>
            </>
          ) : null}
          {event.automatic ? null : (
            <TextButton
              disabled={saving}
              onClick={() => (confirmDelete ? void run(() => portfolioApi.deleteStockEvent(event.id)) : setConfirmDelete(true))}
            >
              {confirmDelete ? "정말 삭제" : "삭제"}
            </TextButton>
          )}
        </div>
      )}
      <FormMessage error={error} />
    </li>
  );
}

function TextButton({ onClick, disabled, children }: { onClick: () => void; disabled?: boolean; children: string }) {
  return (
    <button type="button" disabled={disabled} onClick={onClick} className="min-h-9 px-2 text-zinc-400 transition hover:text-zinc-100 disabled:opacity-50">
      {children}
    </button>
  );
}

/** Notes go to the AI first; what it made of them is shown for checking before anything is saved. */
function AddEvents({ instrumentId, onSaved }: { instrumentId: number; onSaved: () => Promise<void> }) {
  const handleError = usePortfolioErrorHandler();
  const [mode, setMode] = useState<"closed" | "paste" | "review">("closed");
  const [text, setText] = useState("");
  const [drafts, setDrafts] = useState<StockEventInput[]>([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function run(action: () => Promise<void>) {
    setBusy(true);
    setError(null);
    try {
      await action();
    } catch (caught) {
      setError(handleError(caught));
    } finally {
      setBusy(false);
    }
  }
  function parse(event: FormEvent) {
    event.preventDefault();
    void run(async () => {
      setDrafts(await portfolioApi.parseStockEvents(instrumentId, text));
      setMode("review");
    });
  }
  function save(event: FormEvent) {
    event.preventDefault();
    void run(async () => {
      await portfolioApi.addStockEvents(instrumentId, drafts);
      await onSaved();
      setMode("closed");
      setText("");
    });
  }

  if (mode === "closed") {
    return (
      <div className="mt-2 flex flex-wrap gap-2">
        <ActionButton
          onClick={() => {
            setDrafts([blankEvent]);
            setMode("review");
          }}
        >
          + 일정 추가
        </ActionButton>
        <ActionButton onClick={() => setMode("paste")}>📋 메모 붙여넣기</ActionButton>
      </div>
    );
  }
  if (mode === "paste") {
    return (
      <form className="mt-3 grid gap-3" onSubmit={parse}>
        <Field label="점검 메모" hint="AI(Gemini)로 보내 일정으로 나눕니다. 보유 수량이나 매수 단가를 보내고 싶지 않으면 그 줄은 빼세요.">
          <TextArea required rows={8} maxLength={12000} value={text} onChange={(event) => setText(event.target.value)} />
        </Field>
        <div className="flex gap-2">
          <ActionButton type="submit" variant="primary" disabled={busy}>
            {busy ? "나누는 중…" : "일정으로 나누기"}
          </ActionButton>
          <ActionButton disabled={busy} onClick={() => setMode("closed")}>
            취소
          </ActionButton>
        </div>
        <FormMessage error={error} />
      </form>
    );
  }
  return (
    <form className="mt-3 grid gap-3" onSubmit={save}>
      {text ? <p className="text-xs text-amber-200">아직 저장되지 않았습니다. 날짜와 숫자가 맞는지 확인하세요.</p> : null}
      {drafts.map((draft, index) => (
        <div key={index} className="grid gap-2 rounded-lg border border-white/10 p-3">
          <EventFields value={draft} onChange={(next) => setDrafts(drafts.map((old, i) => (i === index ? next : old)))} />
          {drafts.length > 1 ? (
            <div className="-ml-2 text-xs">
              <TextButton onClick={() => setDrafts(drafts.filter((_, i) => i !== index))}>이 항목 빼기</TextButton>
            </div>
          ) : null}
        </div>
      ))}
      <div className="flex gap-2">
        <ActionButton type="submit" variant="primary" disabled={busy}>
          {busy ? "저장 중…" : `${drafts.length}건 저장`}
        </ActionButton>
        <ActionButton disabled={busy} onClick={() => setMode(text ? "paste" : "closed")}>
          {text ? "뒤로" : "취소"}
        </ActionButton>
      </div>
      <FormMessage error={error} />
    </form>
  );
}

function FilingItem({ filing }: { filing: StockFiling }) {
  return (
    <li className="py-2 text-xs">
      <a href={filing.url} target="_blank" rel="noreferrer" className="text-zinc-200 underline-offset-2 hover:underline">
        {filing.level === "URGENT" ? "🚨 " : ""}
        {filing.title}
      </a>{" "}
      <span className="font-mono text-zinc-500">
        {filing.form} · {new Date(filing.filedAt).toLocaleDateString("ko-KR", { timeZone: "Asia/Seoul", month: "numeric", day: "numeric" })}
      </span>
      {filing.summary ? <p className="mt-1 whitespace-pre-line text-zinc-400 [overflow-wrap:anywhere]">{filing.summary}</p> : null}
    </li>
  );
}

const reminderOptions: { key: keyof ReminderSettings; label: string }[] = [
  { key: "alertsEnabled", label: "이 종목 알림 받기" },
  { key: "remindWeek", label: "7일 전" },
  { key: "remindDay", label: "하루 전" },
];

export function StockEventsSection({ instrumentId }: { instrumentId: number }) {
  const load = useCallback(() => portfolioApi.getStockEvents(instrumentId), [instrumentId]);
  const { data, error, reload } = usePortfolioResource(load);
  const handleError = usePortfolioErrorHandler();
  const [settingsError, setSettingsError] = useState<string | null>(null);

  if (!data) {
    return error ? <FormMessage error={error} /> : <p className="text-xs text-zinc-500">일정을 불러오는 중…</p>;
  }
  const sorted = [...data.events].sort(byDate);
  const open = sorted.filter((event) => event.status !== "DONE");
  const done = sorted.filter((event) => event.status === "DONE").reverse();
  const important = data.filings.filter((filing) => filing.level !== "REFERENCE");
  const others = data.filings.filter((filing) => filing.level === "REFERENCE");
  const settings = data.settings ?? { alertsEnabled: true, remindWeek: true, remindDay: true };

  async function changeSetting(key: keyof ReminderSettings, value: boolean) {
    setSettingsError(null);
    try {
      await portfolioApi.updateReminderSettings(instrumentId, { ...settings, [key]: value });
      await reload();
    } catch (caught) {
      setSettingsError(handleError(caught));
    }
  }

  return (
    <section className="rounded-lg border border-white/10 p-4" aria-label="종목 일정">
      <h3 className="text-sm font-medium text-zinc-100">📅 종목 일정</h3>
      {data.sectors ? <p className="mt-1 text-xs text-zinc-400">분야: {data.sectors}</p> : null}
      <FormMessage error={error} />
      {data.tracked ? null : (
        <p className="mt-2 text-xs text-amber-200">보유하거나 관심 종목으로 등록하면 일정을 자동으로 찾고 알림을 보냅니다.</p>
      )}
      {open.length > 0 ? (
        <ul className="mt-1 divide-y divide-white/5">
          {open.map((event) => (
            <EventItem key={event.id} event={event} onSaved={reload} />
          ))}
        </ul>
      ) : (
        <p className="mt-2 text-xs text-zinc-500">등록된 일정이 없습니다.</p>
      )}
      <AddEvents instrumentId={instrumentId} onSaved={reload} />

      {done.length > 0 ? (
        <details className="mt-3 text-xs text-zinc-400">
          <summary className="min-h-9 cursor-pointer py-2">끝난 일정 {done.length}건</summary>
          <ul className="divide-y divide-white/5">
            {done.map((event) => (
              <EventItem key={event.id} event={event} onSaved={reload} />
            ))}
          </ul>
        </details>
      ) : null}

      {data.filings.length > 0 ? (
        <div className="mt-3 border-t border-white/10 pt-3">
          <h4 className="text-xs font-medium text-zinc-300">중요 공시 (최근 {important.length}건)</h4>
          {important.length > 0 ? (
            <ul className="divide-y divide-white/5">
              {important.map((filing) => (
                <FilingItem key={filing.id} filing={filing} />
              ))}
            </ul>
          ) : (
            <p className="mt-1 text-xs text-zinc-500">최근 중요한 공시가 없습니다.</p>
          )}
          {others.length > 0 ? (
            <details className="text-xs text-zinc-400">
              <summary className="min-h-9 cursor-pointer py-2">참고 공시 {others.length}건</summary>
              <ul className="divide-y divide-white/5">
                {others.map((filing) => (
                  <FilingItem key={filing.id} filing={filing} />
                ))}
              </ul>
            </details>
          ) : null}
        </div>
      ) : null}

      <div className="mt-3 grid gap-2 border-t border-white/10 pt-3 text-xs text-zinc-400">
        <div className="flex flex-wrap gap-x-4">
          {reminderOptions.map((option) => (
            <label key={option.key} className="flex min-h-9 items-center gap-2">
              <input
                type="checkbox"
                className="h-4 w-4"
                checked={settings[option.key]}
                disabled={option.key !== "alertsEnabled" && !settings.alertsEnabled}
                onChange={(event) => void changeSetting(option.key, event.target.checked)}
              />
              {option.label}
            </label>
          ))}
        </div>
        <FormMessage error={settingsError} />
        {data.sources.map((source) => (
          <p key={source.name}>
            {source.name} {sourceText(source)}
          </p>
        ))}
      </div>
    </section>
  );
}
