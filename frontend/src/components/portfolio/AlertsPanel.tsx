import { useEffect, useState, type FormEvent } from "react";
import { usePortfolioErrorHandler, usePortfolioResource } from "../../hooks/usePortfolioResource";
import { portfolioApi, type AlertRule, type AlertRuleType } from "../../services/portfolioApi";
import { cn } from "../../utils/cn";
import { ActionButton, EmptyState, Field, FormMessage, NumberInput, Panel, SelectInput, TextInput } from "./fields";
import { formatNumber, parseNumber } from "./labels";

const loadAlerts = () => portfolioApi.getAlerts();
const loadLogs = () => portfolioApi.getNotificationLogs();
const loadInstruments = () => portfolioApi.getInstruments();
const loadIntegrations = () => portfolioApi.getIntegrations();

const ruleTypeLabels: Record<AlertRuleType, string> = {
  PRICE_BELOW: "목표 하한가 이하 (매수·방어선)",
  PRICE_ABOVE: "목표 상한가 이상 (수익 실현)",
  DAILY_CHANGE_PCT: "당일 등락률 도달 (%)",
  RETURN_RATE_ABOVE: "내 평단 대비 수익률 상한 (%)",
  RETURN_RATE_BELOW: "내 평단 대비 수익률 하한 (%)",
};

const statusLabels: Record<string, { text: string; className: string }> = {
  SENT: { text: "발송 완료", className: "text-emerald-300" },
  FAILED: { text: "실패", className: "text-rose-300" },
  SUPPRESSED: { text: "보류 (방해금지·미설정)", className: "text-amber-300" },
};

type AlertsPanelProps = {
  initialInstrumentId?: number | null;
};

export function AlertsPanel({ initialInstrumentId = null }: AlertsPanelProps) {
  const { data: rules, error: loadError, reload: reloadRules } = usePortfolioResource(loadAlerts);
  const { data: logs, reload: reloadLogs } = usePortfolioResource(loadLogs);
  const { data: instruments } = usePortfolioResource(loadInstruments);
  const { data: integrations, reload: reloadIntegrations } = usePortfolioResource(loadIntegrations);
  const handleError = usePortfolioErrorHandler();

  const [instrumentId, setInstrumentId] = useState<string>(initialInstrumentId ? String(initialInstrumentId) : "");
  const [ruleType, setRuleType] = useState<AlertRuleType>("PRICE_BELOW");
  const [threshold, setThreshold] = useState("");
  const [cooldownMinutes, setCooldownMinutes] = useState("240");
  const [oneShot, setOneShot] = useState(false);
  const [memo, setMemo] = useState("");
  const [saving, setSaving] = useState(false);
  const [testing, setTesting] = useState(false);
  const [message, setMessage] = useState<{ error?: string; success?: string }>({});

  useEffect(() => {
    if (initialInstrumentId != null) {
      setInstrumentId(String(initialInstrumentId));
    }
  }, [initialInstrumentId]);

  const discordConfigured = !!integrations?.discord?.configured;
  const priceRule = ruleType === "PRICE_ABOVE" || ruleType === "PRICE_BELOW";
  const hasGlobalDropPreset =
    rules?.some(
      (r) => r.enabled && r.instrumentId == null && r.ruleType === "DAILY_CHANGE_PCT" && r.thresholdValue <= -3,
    ) ?? false;

  async function handleEnableDownsidePreset() {
    setSaving(true);
    setMessage({});
    try {
      await portfolioApi.createAlert({
        instrumentId: null,
        ruleType: "DAILY_CHANGE_PCT",
        thresholdValue: -3,
        oneShot: false,
        cooldownMinutes: 240,
        enabled: true,
        memo: "장중 악재 급락(-3% 이하) 자동 경보",
      });
      setMessage({ success: "🚨 보유·관심 전체 일간 -3% 이하 급락(악재) 자동 경보를 켰습니다." });
      await reloadRules();
    } catch (err) {
      setMessage({ error: handleError(err) });
    } finally {
      setSaving(false);
    }
  }

  async function handleCreate(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const parsedThreshold = parseNumber(threshold);
    if (parsedThreshold == null) {
      setMessage({ error: "기준값을 숫자로 입력하세요." });
      return;
    }
    if (priceRule && !instrumentId) {
      setMessage({ error: "목표가 알림은 종목을 선택해야 합니다." });
      return;
    }

    setSaving(true);
    setMessage({});
    try {
      await portfolioApi.createAlert({
        instrumentId: instrumentId ? Number(instrumentId) : null,
        ruleType,
        thresholdValue: parsedThreshold,
        oneShot,
        cooldownMinutes: Number(cooldownMinutes) || 240,
        enabled: true,
        memo: memo.trim() || null,
      });
      setThreshold("");
      setMemo("");
      setMessage({ success: "알림 규칙을 추가했습니다." });
      await reloadRules();
    } catch (err) {
      setMessage({ error: handleError(err) });
    } finally {
      setSaving(false);
    }
  }

  async function handleToggle(rule: AlertRule) {
    try {
      await portfolioApi.updateAlert(rule.id, {
        instrumentId: rule.instrumentId,
        ruleType: rule.ruleType,
        thresholdValue: rule.thresholdValue,
        oneShot: rule.oneShot,
        cooldownMinutes: rule.cooldownMinutes,
        enabled: !rule.enabled,
        memo: rule.memo,
      });
      await reloadRules();
    } catch (err) {
      setMessage({ error: handleError(err) });
    }
  }

  async function handleDelete(id: number) {
    if (!window.confirm("이 알림 규칙을 삭제할까요?")) return;
    try {
      await portfolioApi.deleteAlert(id);
      await reloadRules();
    } catch (err) {
      setMessage({ error: handleError(err) });
    }
  }

  async function handleTestPush() {
    setTesting(true);
    setMessage({});
    try {
      await portfolioApi.sendTestNotification();
      setMessage({ success: "연결된 모든 Discord 채널로 테스트 알림을 보냈습니다. 채널마다 도착했는지 확인하세요!" });
      await Promise.all([reloadLogs(), reloadIntegrations()]);
    } catch (err) {
      setMessage({ error: handleError(err) });
    } finally {
      setTesting(false);
    }
  }

  return (
    <div className="grid gap-6">
      <Panel
        title="Discord 모바일 알림 연결"
        description="5분 시세 수집마다 조건을 검사해 동시 도달한 경보를 1건의 Discord 메시지로 묶어 보냅니다. 자정~07:00(주말은 09:30)에 도달한 종목은 모아 두었다가 아침에 1건으로 보냅니다. 보유 종목이 하루 10% 이상 움직이면 시간과 관계없이 바로 보냅니다."
        actions={
          <ActionButton
            variant="primary"
            disabled={!discordConfigured || testing}
            onClick={handleTestPush}
            title={discordConfigured ? "Discord 채널로 즉시 테스트 알림 발송" : "DISCORD_WEBHOOK_URL을 먼저 등록하세요"}
          >
            {testing ? "전송 중…" : "테스트 알림 보내기"}
          </ActionButton>
        }
      >
        <div className="flex flex-wrap items-center justify-between gap-2 rounded-md border border-white/10 px-4 py-3 text-sm">
          <span className="flex items-center gap-2 text-zinc-100">
            <span aria-hidden="true" className={`h-2 w-2 rounded-full ${discordConfigured ? "bg-emerald-300" : "bg-zinc-600"}`} />
            Discord Webhook: {discordConfigured ? "연결됨" : "미설정 (GitHub Secrets에 DISCORD_WEBHOOK_URL 등록 필요)"}
          </span>
          {integrations?.discord?.lastResult ? (
            <span className="text-xs text-zinc-400">{integrations.discord.lastResult}</span>
          ) : null}
        </div>
      </Panel>

      <Panel
        title="시세·수익률 알림 규칙 추가"
        description="당일 등락률은 양수(예: 3 → ±3% 급등락 모두) 또는 음수(예: -3 → -3% 이하 하락만)로 설정할 수 있습니다. 보유 종목뿐 아니라 관심 종목에도 동일하게 동작합니다."
        actions={
          hasGlobalDropPreset ? (
            <span className="rounded-lg border border-emerald-300/30 bg-emerald-300/10 px-2.5 py-1 text-xs font-medium text-emerald-200">
              ✅ 전체 -3% 급락 경보 켜짐
            </span>
          ) : (
            <ActionButton disabled={saving} onClick={() => void handleEnableDownsidePreset()}>
              🚨 전체 -3% 급락(악재) 경보 켜기
            </ActionButton>
          )
        }
      >
        <form className="grid gap-4" onSubmit={handleCreate}>
          <FormMessage error={message.error ?? loadError} success={message.success} />
          <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
            <Field label="알림 조건">
              <SelectInput value={ruleType} onChange={(e) => setRuleType(e.target.value as AlertRuleType)}>
                {Object.entries(ruleTypeLabels).map(([key, label]) => (
                  <option key={key} value={key}>
                    {label}
                  </option>
                ))}
              </SelectInput>
            </Field>

            <Field label={priceRule ? "대상 종목 (필수)" : "대상 종목 (비우면 전체 보유·관심 종목)"}>
              <SelectInput value={instrumentId} onChange={(e) => setInstrumentId(e.target.value)}>
                <option value="">{priceRule ? "종목 선택…" : "전체 보유 · 관심 종목"}</option>
                {instruments
                  ?.filter((inst) => inst.active)
                  .map((inst) => (
                    <option key={inst.id} value={inst.id}>
                      {inst.name} ({inst.symbol})
                    </option>
                  ))}
              </SelectInput>
            </Field>

            <Field
              label={priceRule ? "목표 가격" : "기준 비율 (%)"}
              hint={priceRule ? "예: 250,000" : "예: 3 (±3%) 또는 -10 (-10%)"}
            >
              <NumberInput required value={threshold} onChange={(e) => setThreshold(e.target.value)} placeholder={priceRule ? "250000" : "3"} />
            </Field>

            <Field label="재알림 대기 (분)" hint="기본 240분 (4시간 스팸 방지)">
              <NumberInput value={cooldownMinutes} onChange={(e) => setCooldownMinutes(e.target.value)} />
            </Field>
          </div>

          <div className="grid gap-3 sm:grid-cols-[1fr_auto] sm:items-end">
            <Field label="메모 (선택)" hint="알림 메시지에 함께 표시됩니다 (예: 1차 분할매수 구간)">
              <TextInput maxLength={200} value={memo} onChange={(e) => setMemo(e.target.value)} placeholder="예: 추가매수 점검 구간" />
            </Field>
            <label className="flex h-10 items-center gap-2 text-xs text-zinc-300">
              <input
                type="checkbox"
                checked={oneShot}
                onChange={(e) => setOneShot(e.target.checked)}
                className="rounded border-white/20 bg-surface-900"
              />
              1회 도달 후 자동 끄기
            </label>
          </div>

          <div>
            <ActionButton type="submit" variant="primary" disabled={saving}>
              {saving ? "저장 중…" : "규칙 추가"}
            </ActionButton>
          </div>
        </form>
      </Panel>

      <Panel title="등록된 알림 규칙">
        {!rules || rules.length === 0 ? (
          <EmptyState>등록된 알림 규칙이 없습니다.</EmptyState>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full min-w-[640px] text-left text-sm">
              <thead className="text-xs text-zinc-500">
                <tr className="border-b border-white/10">
                  <th className="py-2 pr-3 font-medium">대상</th>
                  <th className="py-2 pr-3 font-medium">조건</th>
                  <th className="py-2 pr-3 text-right font-medium">기준값</th>
                  <th className="py-2 pr-3 font-medium">쿨다운 / 최근 발동</th>
                  <th className="py-2 text-right font-medium">상태 · 관리</th>
                </tr>
              </thead>
              <tbody>
                {rules.map((rule) => {
                  const isPrice = rule.ruleType === "PRICE_ABOVE" || rule.ruleType === "PRICE_BELOW";
                  return (
                    <tr key={rule.id} className="border-b border-white/5">
                      <td className="py-2.5 pr-3 text-zinc-100">
                        {rule.instrumentName ? (
                          <>
                            {rule.instrumentName} <span className="font-mono text-xs text-zinc-500">{rule.instrumentSymbol}</span>
                          </>
                        ) : (
                          <span className="text-cyan-200">전체 보유 종목</span>
                        )}
                        {rule.memo ? <span className="block text-xs text-zinc-500">{rule.memo}</span> : null}
                      </td>
                      <td className="py-2.5 pr-3 text-zinc-300">
                        {ruleTypeLabels[rule.ruleType]}
                        {rule.oneShot ? <span className="ml-1.5 rounded bg-white/[0.06] px-1.5 py-0.5 text-xs text-zinc-400">1회성</span> : null}
                      </td>
                      <td className="py-2.5 pr-3 text-right font-mono tabular-nums text-zinc-100">
                        {formatNumber(rule.thresholdValue, true)}
                        {isPrice ? "" : "%"}
                      </td>
                      <td className="py-2.5 pr-3 text-xs text-zinc-400">
                        {rule.cooldownMinutes}분
                        {rule.lastTriggeredAt ? (
                          <span className="block text-zinc-500">최근 {rule.lastTriggeredAt.slice(0, 16).replace("T", " ")}</span>
                        ) : null}
                      </td>
                      <td className="py-2.5 text-right">
                        <div className="inline-flex items-center gap-2">
                          <button
                            type="button"
                            onClick={() => void handleToggle(rule)}
                            className={cn(
                              "rounded border px-2 py-1 text-xs font-medium",
                              rule.enabled
                                ? "border-emerald-300/30 bg-emerald-300/10 text-emerald-200"
                                : "border-white/10 text-zinc-500",
                            )}
                          >
                            {rule.enabled ? "켜짐" : "꺼짐"}
                          </button>
                          <button
                            type="button"
                            onClick={() => void handleDelete(rule.id)}
                            className="text-xs text-rose-300 hover:underline"
                          >
                            삭제
                          </button>
                        </div>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </Panel>

      <Panel title="최근 알림 발송 로그" description="최근 30건의 Discord 전송·보류·실패 내역입니다.">
        {!logs || logs.length === 0 ? (
          <EmptyState>아직 발송 내역이 없습니다.</EmptyState>
        ) : (
          <ul className="grid gap-2 text-xs">
            {logs.map((item) => {
              const badge = statusLabels[item.status] ?? { text: item.status, className: "text-zinc-400" };
              return (
                <li key={item.id} className="flex flex-wrap items-center justify-between gap-2 rounded-md border border-white/10 px-3.5 py-2.5">
                  <div className="min-w-0">
                    <p className="font-medium text-zinc-200">{item.title}</p>
                    {item.errorMessage ? <p className="mt-0.5 text-rose-300">{item.errorMessage}</p> : null}
                  </div>
                  <div className="flex shrink-0 items-center gap-3 font-mono">
                    <span className={badge.className}>{badge.text}</span>
                    <span className="text-zinc-500">{item.sentAt.slice(0, 16).replace("T", " ")}</span>
                  </div>
                </li>
              );
            })}
          </ul>
        )}
      </Panel>
    </div>
  );
}
