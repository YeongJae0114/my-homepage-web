import { useEffect, useRef, useState, type FormEvent, type ReactNode } from "react";
import { usePortfolioErrorHandler, usePortfolioResource } from "../../hooks/usePortfolioResource";
import {
  portfolioApi,
  type AdvisorThreadDetail,
  type InvestorHorizon,
  type RiskTolerance,
} from "../../services/portfolioApi";
import { cn } from "../../utils/cn";
import { ActionButton, Field, FormMessage, NumberInput, SelectInput, TextArea } from "./fields";
import { formatKrw, formatPercent, parseNumber } from "./labels";

const loadProfile = () => portfolioApi.getAdvisorProfile();
const loadThreads = () => portfolioApi.getAdvisorThreads();
const loadIntegrations = () => portfolioApi.getIntegrations();

const QUICK_PROMPTS = [
  {
    label: "💰 이번 달 여유자금 배분",
    question: "이번 달 여유자금이 생겼는데, 지금 내 계좌(ISA·퇴직연금 DC) 비중과 한도를 고려해서 어디에 어떻게 배분하는 게 좋을지 Option A/B로 조언해 줘.",
  },
  {
    label: "🩹 물린 종목 대응 전략",
    question: "현재 마이너스 폭이 큰 보유 종목을 버티기·분할매수·비중축소 중 어떤 기준과 금액 시뮬레이션으로 대응하면 좋을지 현실적으로 코칭해 줘.",
  },
  {
    label: "🏦 ISA·퇴직연금 절세/한도 첨삭",
    question: "내 ISA와 퇴직연금 DC 계좌의 종목 배치가 한국 절세 혜택과 퇴직연금 안전자산 30% 규정 관점에서 잘 짜여 있는지 첨삭해 줘.",
  },
  {
    label: "🛡️ 하락장 방어 시뮬레이션",
    question: "미국 증시가 15% 조정받거나 원/달러 환율이 하락하면 내 포트폴리오는 얼마나 흔들리고, 지금 미리 점검해 둘 안전장치가 있는지 조언해 줘.",
  },
  {
    label: "🎯 내 종목 알림 가격 추천",
    question: "내가 보유한 종목들에 대해 각각 매수 고민 가격이나 주의해서 볼 등락률 Discord 알림 기준선을 추천해 줘.",
  },
] as const;

const horizonLabels: Record<InvestorHorizon, string> = {
  SHORT: "단기 (1~3년)",
  MEDIUM: "중기 (3~7년)",
  LONG: "장기·노후 (10년+)",
};

const riskLabels: Record<RiskTolerance, string> = {
  CONSERVATIVE: "안정 추구",
  BALANCED: "균형 (지수 중심)",
  AGGRESSIVE: "적극 성장",
};

function renderInlineBold(text: string): ReactNode[] {
  const parts = text.split(/(\*\*[^*]+\*\*)/g);
  return parts.map((part, idx) =>
    part.startsWith("**") && part.endsWith("**") ? (
      <strong key={idx} className="font-semibold text-zinc-50">
        {part.slice(2, -2)}
      </strong>
    ) : (
      <span key={idx}>{part}</span>
    ),
  );
}

/** Lightweight, zero-dependency markdown renderer tuned for coach advice cards. */
function CoachMarkdown({ text }: { text: string }) {
  const lines = text.split(/\r?\n/);
  return (
    <div className="grid gap-2 text-sm leading-relaxed text-zinc-200">
      {lines.map((rawLine, index) => {
        const line = rawLine.trim();
        if (!line) return <div key={index} className="h-1" />;
        if (line.startsWith("### ")) {
          return (
            <h4 key={index} className="mt-2 border-b border-white/10 pb-1 text-sm font-semibold text-emerald-200">
              {line.slice(4)}
            </h4>
          );
        }
        if (line.startsWith("## ")) {
          return (
            <h3 key={index} className="mt-2 text-base font-semibold text-zinc-50">
              {line.slice(3)}
            </h3>
          );
        }
        if (line.startsWith("- ") || line.startsWith("* ")) {
          const body = line.slice(2);
          const isOption = body.includes("Option A") || body.includes("Option B");
          return (
            <div
              key={index}
              className={cn(
                "rounded-md px-3 py-2 text-xs sm:text-sm",
                isOption ? "border border-cyan-300/20 bg-cyan-300/[0.05]" : "bg-white/[0.02]",
              )}
            >
              <span className="mr-1.5 text-emerald-300">•</span>
              {renderInlineBold(body)}
            </div>
          );
        }
        if (/^\d+\.\s/.test(line)) {
          return (
            <p key={index} className="pl-2 text-xs text-zinc-200 sm:text-sm">
              {renderInlineBold(line)}
            </p>
          );
        }
        if (line.startsWith("*") && line.endsWith("*") && !line.startsWith("**")) {
          return (
            <p key={index} className="mt-2 text-xs text-zinc-500">
              {line.slice(1, -1)}
            </p>
          );
        }
        return <p key={index}>{renderInlineBold(line)}</p>;
      })}
    </div>
  );
}

type AdvisorPopupModalProps = {
  open: boolean;
  initialPrompt?: string | null;
  onConsumeInitialPrompt?: () => void;
  onClose: () => void;
};

export function AdvisorPopupModal({ open, initialPrompt, onConsumeInitialPrompt, onClose }: AdvisorPopupModalProps) {
  const { data: profile, reload: reloadProfile } = usePortfolioResource(loadProfile);
  const { data: threads, reload: reloadThreads } = usePortfolioResource(loadThreads);
  const { data: integrations } = usePortfolioResource(loadIntegrations);
  const handleError = usePortfolioErrorHandler();

  const [activeThread, setActiveThread] = useState<AdvisorThreadDetail | null>(null);
  const [question, setQuestion] = useState("");
  const [showProfileForm, setShowProfileForm] = useState(false);
  const [monthlyText, setMonthlyText] = useState("0");
  const [horizon, setHorizon] = useState<InvestorHorizon>("LONG");
  const [riskTolerance, setRiskTolerance] = useState<RiskTolerance>("BALANCED");
  const [goal, setGoal] = useState("");
  const [savingProfile, setSavingProfile] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [sharingId, setSharingId] = useState<number | null>(null);
  const [feedback, setFeedback] = useState<{ error?: string; success?: string }>({});
  const scrollEndRef = useRef<HTMLDivElement | null>(null);
  const autoPromptSentRef = useRef<string | null>(null);

  const geminiConfigured = !!integrations?.gemini?.configured;
  const discordConfigured = !!integrations?.discord?.configured;
  const hasGenerating = activeThread?.messages.some((m) => m.status === "GENERATING") ?? false;

  useEffect(() => {
    if (!profile) return;
    setMonthlyText(profile.monthlyContributionKrw ? String(profile.monthlyContributionKrw) : "");
    setHorizon(profile.horizon);
    setRiskTolerance(profile.riskTolerance);
    setGoal(profile.investmentGoal ?? "");
  }, [profile]);

  useEffect(() => {
    if (!open) return;
    function onKeyDown(event: KeyboardEvent) {
      if (event.key === "Escape") onClose();
    }
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [open, onClose]);

  // Auto-run contextual holding prompt when opened from a specific stock row/insight modal.
  useEffect(() => {
    if (!open || !initialPrompt || autoPromptSentRef.current === initialPrompt) return;
    autoPromptSentRef.current = initialPrompt;
    onConsumeInitialPrompt?.();
    if (geminiConfigured) {
      void sendQuestion(initialPrompt, null);
    } else {
      setQuestion(initialPrompt);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open, initialPrompt, geminiConfigured]);

  useEffect(() => {
    if (!open) {
      autoPromptSentRef.current = null;
    }
  }, [open]);

  // Poll every 2 seconds while assistant is GENERATING.
  useEffect(() => {
    if (!open || !activeThread || !hasGenerating) return;
    const timer = window.setInterval(async () => {
      try {
        const updated = await portfolioApi.getAdvisorThread(activeThread.id);
        setActiveThread(updated);
        if (!updated.messages.some((m) => m.status === "GENERATING")) {
          await reloadThreads();
        }
      } catch {
        // transient polling hiccup
      }
    }, 2000);
    return () => window.clearInterval(timer);
  }, [open, activeThread, hasGenerating, reloadThreads]);

  useEffect(() => {
    if (open && activeThread?.messages.length) {
      scrollEndRef.current?.scrollIntoView({ behavior: "smooth" });
    }
  }, [open, activeThread?.messages.length, hasGenerating]);

  async function sendQuestion(promptText: string, threadId: number | null) {
    const trimmed = promptText.trim();
    if (!trimmed) return;
    setSubmitting(true);
    setFeedback({});
    try {
      const updated = await portfolioApi.askAdvisor({ threadId, question: trimmed });
      setActiveThread(updated);
      setQuestion("");
      await reloadThreads();
    } catch (err) {
      setFeedback({ error: handleError(err) });
    } finally {
      setSubmitting(false);
    }
  }

  async function handleSelectThread(threadIdText: string) {
    setFeedback({});
    if (!threadIdText) {
      setActiveThread(null);
      return;
    }
    try {
      const loaded = await portfolioApi.getAdvisorThread(Number(threadIdText));
      setActiveThread(loaded);
    } catch (err) {
      setFeedback({ error: handleError(err) });
    }
  }

  async function handleDeleteCurrentThread() {
    if (!activeThread || !window.confirm("이 상담 대화를 삭제할까요?")) return;
    try {
      await portfolioApi.deleteAdvisorThread(activeThread.id);
      setActiveThread(null);
      await reloadThreads();
    } catch (err) {
      setFeedback({ error: handleError(err) });
    }
  }

  async function handleSaveProfile(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setSavingProfile(true);
    setFeedback({});
    try {
      await portfolioApi.updateAdvisorProfile({
        monthlyContributionKrw: parseNumber(monthlyText) ?? 0,
        horizon,
        riskTolerance,
        investmentGoal: goal.trim() || null,
      });
      await reloadProfile();
      setShowProfileForm(false);
      setFeedback({ success: "투자 프로필을 저장했습니다. 다음 코치 조언부터 즉시 반영됩니다." });
    } catch (err) {
      setFeedback({ error: handleError(err) });
    } finally {
      setSavingProfile(false);
    }
  }

  async function handleShareDiscord(messageId: number) {
    setSharingId(messageId);
    setFeedback({});
    try {
      await portfolioApi.shareAdvisorMessageToDiscord(messageId);
      setFeedback({ success: "코치 조언을 내 핸드폰 Discord로 전송했습니다!" });
    } catch (err) {
      setFeedback({ error: handleError(err) });
    } finally {
      setSharingId(null);
    }
  }

  if (!open) return null;

  const ctx = profile?.contextSummary;

  return (
    <div
      className="fixed inset-0 z-50 flex justify-end bg-black/70 backdrop-blur-sm"
      role="dialog"
      aria-modal="true"
      aria-label="전담 AI 투자 코치"
      onClick={onClose}
    >
      <div
        className="flex h-full w-full max-w-2xl flex-col border-l border-white/10 bg-surface-950 shadow-2xl"
        onClick={(event) => event.stopPropagation()}
      >
        {/* Top Header */}
        <div className="border-b border-white/10 px-4 py-3.5 sm:px-6">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex items-center gap-2">
              <span className="inline-flex h-7 w-7 items-center justify-center rounded-full bg-emerald-300/15 text-sm">💬</span>
              <div>
                <h2 className="text-base font-semibold text-zinc-50">전담 AI 투자 코치</h2>
                <p className="text-xs text-zinc-400">내 ISA · 퇴직연금 비중과 평단을 바탕으로 시나리오 조언</p>
              </div>
            </div>
            <div className="flex items-center gap-1.5">
              <button
                type="button"
                onClick={() => setShowProfileForm((v) => !v)}
                className={cn(
                  "rounded-md border px-2.5 py-1.5 text-xs font-medium transition",
                  showProfileForm
                    ? "border-emerald-300/40 bg-emerald-300/15 text-emerald-100"
                    : "border-white/10 text-zinc-300 hover:bg-white/[0.06]",
                )}
              >
                내 프로필 ⚙
              </button>
              <button
                type="button"
                onClick={onClose}
                className="rounded-md border border-white/10 px-2.5 py-1.5 text-xs text-zinc-400 hover:bg-white/[0.06] hover:text-zinc-100"
              >
                닫기 ✕
              </button>
            </div>
          </div>

          {/* Live Portfolio Context Ribbon */}
          {ctx ? (
            <div className="mt-3 flex flex-wrap items-center gap-2 text-xs">
              <span className="rounded bg-white/[0.05] px-2 py-1 font-mono text-zinc-200">순자산 {formatKrw(ctx.netWorthKrw)}</span>
              {ctx.usExposurePct != null ? (
                <span className="rounded bg-white/[0.05] px-2 py-1 text-zinc-300">
                  미국 노출 {formatPercent(ctx.usExposurePct).replace("+", "")}
                </span>
              ) : null}
              {ctx.dcRiskAssetPct != null ? (
                <span
                  className={cn(
                    "rounded border px-2 py-1 font-mono",
                    ctx.dcRiskLimitWarning
                      ? "border-amber-300/40 bg-amber-400/10 text-amber-200"
                      : "border-white/10 bg-white/[0.04] text-zinc-300",
                  )}
                  title="퇴직연금(DC/IRP)은 법적으로 위험자산 70% 이하 · 안전자산 30% 이상 유지가 필요합니다."
                >
                  DC 위험자산 {ctx.dcRiskAssetPct}% / 70% {ctx.dcRiskLimitWarning ? "⚠" : ""}
                </span>
              ) : null}
              <span className="rounded bg-white/[0.05] px-2 py-1 text-zinc-400">
                월 여력 {profile?.monthlyContributionKrw ? formatKrw(profile.monthlyContributionKrw) : "미설정"} · {horizonLabels[profile?.horizon ?? "LONG"]}
              </span>
            </div>
          ) : null}

          {/* Thread Switcher */}
          <div className="mt-3 flex items-center gap-2">
            <SelectInput
              aria-label="상담 내역 선택"
              className="py-1.5 text-xs"
              value={activeThread ? String(activeThread.id) : ""}
              onChange={(e) => void handleSelectThread(e.target.value)}
            >
              <option value="">✨ 새 상담 시작하기</option>
              {threads?.map((t) => (
                <option key={t.id} value={t.id}>
                  {t.updatedAt.slice(5, 10)} · {t.title}
                </option>
              ))}
            </SelectInput>
            {activeThread ? (
              <button
                type="button"
                onClick={() => void handleDeleteCurrentThread()}
                className="shrink-0 rounded-md border border-rose-300/20 px-2.5 py-1.5 text-xs text-rose-300 hover:bg-rose-400/10"
              >
                삭제
              </button>
            ) : null}
          </div>
        </div>

        {/* Collapsible Investor Profile Form */}
        {showProfileForm ? (
          <form onSubmit={handleSaveProfile} className="grid gap-3 border-b border-white/10 bg-white/[0.03] px-4 py-4 sm:px-6">
            <p className="text-xs font-medium text-emerald-200">내 투자 프로필 설정 (코치 조언의 현실성을 높여줍니다)</p>
            <div className="grid gap-3 sm:grid-cols-3">
              <Field label="월 추가 투자 여력 (원)">
                <NumberInput value={monthlyText} onChange={(e) => setMonthlyText(e.target.value)} placeholder="500000" />
              </Field>
              <Field label="투자 기간">
                <SelectInput value={horizon} onChange={(e) => setHorizon(e.target.value as InvestorHorizon)}>
                  {Object.entries(horizonLabels).map(([k, v]) => (
                    <option key={k} value={k}>
                      {v}
                    </option>
                  ))}
                </SelectInput>
              </Field>
              <Field label="투자 성향">
                <SelectInput value={riskTolerance} onChange={(e) => setRiskTolerance(e.target.value as RiskTolerance)}>
                  {Object.entries(riskLabels).map(([k, v]) => (
                    <option key={k} value={k}>
                      {v}
                    </option>
                  ))}
                </SelectInput>
              </Field>
            </div>
            <Field label="현재 가장 큰 고민 / 나만의 투자 원칙">
              <TextArea
                rows={2}
                maxLength={500}
                value={goal}
                onChange={(e) => setGoal(e.target.value)}
                placeholder="예: 미국 S&P500 중심으로 적립하되, ISA 현대차 손실을 어떻게 대응할지 고민 중"
              />
            </Field>
            <div className="flex justify-end gap-2">
              <ActionButton variant="ghost" onClick={() => setShowProfileForm(false)}>
                닫기
              </ActionButton>
              <ActionButton type="submit" variant="primary" disabled={savingProfile}>
                {savingProfile ? "저장 중…" : "프로필 저장"}
              </ActionButton>
            </div>
          </form>
        ) : null}

        {/* Main Scrollable Conversation Area */}
        <div className="flex-1 overflow-y-auto px-4 py-4 sm:px-6">
          <div className="grid gap-4">
            <FormMessage error={feedback.error} success={feedback.success} />

            {!geminiConfigured ? (
              <div className="rounded-lg border border-amber-300/30 bg-amber-400/10 p-4 text-xs text-amber-200">
                `GEMINI_API_KEY`가 설정되어 있지 않아 AI 코치 응답을 생성할 수 없습니다. GitHub Secrets에 키를 등록한 뒤 이용해 주세요.
              </div>
            ) : null}

            {/* Quick Coaching Presets (always visible on fresh chat) */}
            {!activeThread ? (
              <div className="grid gap-3">
                <p className="text-xs font-medium text-zinc-400">자주 묻는 실전 코칭 주제 (클릭하면 바로 내 계좌 기준으로 조언합니다)</p>
                <div className="flex flex-wrap gap-2">
                  {QUICK_PROMPTS.map((preset) => (
                    <button
                      key={preset.label}
                      type="button"
                      disabled={!geminiConfigured || submitting}
                      onClick={() => void sendQuestion(preset.question, null)}
                      className="rounded-lg border border-white/10 bg-white/[0.04] px-3 py-2 text-left text-xs font-medium text-zinc-200 transition hover:border-emerald-300/40 hover:bg-emerald-300/10 disabled:opacity-50"
                    >
                      {preset.label}
                    </button>
                  ))}
                </div>
              </div>
            ) : null}

            {/* Conversation Messages */}
            {activeThread?.messages.map((msg) => (
              <div
                key={msg.id}
                className={cn(
                  "rounded-xl border p-4",
                  msg.role === "USER"
                    ? "ml-6 border-emerald-300/20 bg-emerald-300/[0.08] text-sm text-zinc-100"
                    : "border-white/10 bg-white/[0.03]",
                )}
              >
                <div className="mb-2 flex items-center justify-between gap-2 text-xs text-zinc-400">
                  <span className="font-semibold text-zinc-200">
                    {msg.role === "USER" ? "👤 나의 질문" : "🧑‍💼 전담 투자 코치"}
                  </span>
                  {msg.modelName ? <span className="font-mono text-[11px] text-zinc-500">{msg.modelName}</span> : null}
                </div>

                {msg.status === "GENERATING" ? (
                  <p className="py-4 text-xs text-emerald-200">
                    내 계좌 비중·퇴직연금 한도·종목 추세를 검토해 맞춤 시나리오를 작성하고 있습니다…
                  </p>
                ) : msg.status === "FAILED" ? (
                  <p className="text-xs text-rose-300">답변 생성 실패: {msg.errorMessage ?? "잠시 후 다시 시도해 주세요."}</p>
                ) : msg.role === "USER" ? (
                  <p className="whitespace-pre-wrap">{msg.contentMarkdown}</p>
                ) : (
                  <>
                    <CoachMarkdown text={msg.contentMarkdown} />
                    {discordConfigured ? (
                      <div className="mt-3 flex justify-end border-t border-white/10 pt-2.5">
                        <button
                          type="button"
                          disabled={sharingId === msg.id}
                          onClick={() => void handleShareDiscord(msg.id)}
                          className="rounded-md border border-white/10 bg-white/[0.05] px-2.5 py-1 text-xs font-medium text-zinc-200 transition hover:border-cyan-300/40 hover:bg-cyan-300/10 disabled:opacity-50"
                        >
                          {sharingId === msg.id ? "전송 중…" : "📲 이 조언 내 Discord로 보내기"}
                        </button>
                      </div>
                    ) : null}
                  </>
                )}
              </div>
            ))}
            <div ref={scrollEndRef} />
          </div>
        </div>

        {/* Bottom Follow-up Input */}
        <form
          onSubmit={(e) => {
            e.preventDefault();
            void sendQuestion(question, activeThread?.id ?? null);
          }}
          className="border-t border-white/10 bg-surface-900/60 px-4 py-3 sm:px-6"
        >
          <div className="flex items-end gap-2">
            <TextArea
              rows={2}
              maxLength={1500}
              disabled={!geminiConfigured || submitting || hasGenerating}
              value={question}
              onChange={(e) => setQuestion(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter" && !e.shiftKey) {
                  e.preventDefault();
                  if (question.trim() && !submitting && !hasGenerating && geminiConfigured) {
                    void sendQuestion(question, activeThread?.id ?? null);
                  }
                }
              }}
              placeholder={
                activeThread
                  ? "코치에게 이어서 물어보세요 (Enter 전송 / Shift+Enter 줄바꿈)…"
                  : "예: 현대차 5주 평단이 56만원인데 25만원에 추가 매수하는 게 나을까?"
              }
            />
            <ActionButton
              type="submit"
              variant="primary"
              className="shrink-0"
              disabled={!geminiConfigured || submitting || hasGenerating || !question.trim()}
            >
              {submitting || hasGenerating ? "작성 중" : "질문"}
            </ActionButton>
          </div>
        </form>
      </div>
    </div>
  );
}
