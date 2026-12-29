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
    title: "이번 달 여유자금 배분",
    subtitle: "ISA · 퇴직연금 비중과 한도 기준 선택지 1안/2안",
    question:
      "이번 달 여유자금이 생겼는데, 지금 내 계좌(ISA·퇴직연금) 비중과 한도를 고려해서 어디에 어떻게 배분하는 게 좋을지 쉬운 한국어 선택지 1안/2안으로 조언해 줘.",
  },
  {
    title: "물린 종목 대응 전략",
    subtitle: "버티기 · 분할매수 · 비중축소 금액 시뮬레이션",
    question:
      "현재 마이너스 폭이 큰 보유 종목을 버티기·분할매수·비중축소 중 어떤 기준과 금액 시뮬레이션으로 대응하면 좋을지 현실적으로 코칭해 줘.",
  },
  {
    title: "ISA · 퇴직연금 절세/한도 점검",
    subtitle: "절세 혜택 & DC 안전자산 30% 규정 첨삭",
    question:
      "내 ISA와 퇴직연금 DC 계좌의 종목 배치가 한국 절세 혜택과 퇴직연금 안전자산 30% 규정 관점에서 잘 짜여 있는지 첨삭해 줘.",
  },
  {
    title: "하락장 방어 시뮬레이션",
    subtitle: "미국장 -15% · 환율 하락 시 계좌 영향 분석",
    question:
      "미국 증시가 15% 조정받거나 원/달러 환율이 하락하면 내 포트폴리오는 얼마나 흔들리고, 지금 미리 점검해 둘 안전장치가 있는지 조언해 줘.",
  },
  {
    title: "내 종목 알림 기준선 추천",
    subtitle: "보유 종목별 매수 고민가 · 등락률 알림 제안",
    question:
      "내가 보유한 종목들에 대해 각각 매수 고민 가격이나 주의해서 볼 등락률 Discord 알림 기준선을 추천해 줘.",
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

/* Crisp minimal inline icons matching the site's clean aesthetic */
function SparkIcon({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" className={className} aria-hidden="true">
      <path
        strokeLinecap="round"
        strokeLinejoin="round"
        d="M9.813 15.904 9 18.75l-.813-2.846a4.5 4.5 0 0 0-3.09-3.09L2.25 12l2.846-.813a4.5 4.5 0 0 0 3.09-3.09L9 5.25l.813 2.846a4.5 4.5 0 0 0 3.09 3.09L15.75 12l-2.846.813a4.5 4.5 0 0 0-3.09 3.09ZM18.259 8.715 18 9.75l-.259-1.035a3.375 3.375 0 0 0-2.455-2.456L14.25 6l1.036-.259a3.375 3.375 0 0 0 2.455-2.456L18 2.25l.259 1.035a3.375 3.375 0 0 0 2.456 2.456L21.75 6l-1.035.259a3.375 3.375 0 0 0-2.456 2.456Z"
      />
    </svg>
  );
}

function HistoryIcon({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" className={className} aria-hidden="true">
      <path strokeLinecap="round" strokeLinejoin="round" d="M12 6v6l4 2m6-2a10 10 0 1 1-2.93-7.07L21 7m0-4v4h-4" />
    </svg>
  );
}

function SlidersIcon({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" className={className} aria-hidden="true">
      <path
        strokeLinecap="round"
        strokeLinejoin="round"
        d="M10.5 6h9.75M10.5 6a1.5 1.5 0 1 1-3 0m3 0a1.5 1.5 0 1 0-3 0M3.75 6H7.5m3 12h9.75m-9.75 0a1.5 1.5 0 0 1-3 0m3 0a1.5 1.5 0 0 0-3 0m-3.75 0H7.5m9-6h3.75m-3.75 0a1.5 1.5 0 0 1-3 0m3 0a1.5 1.5 0 0 0-3 0m-9.75 0h9.75"
      />
    </svg>
  );
}

function ExpandIcon({ expanded, className }: { expanded: boolean; className?: string }) {
  return expanded ? (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" className={className} aria-hidden="true">
      <path strokeLinecap="round" strokeLinejoin="round" d="M9 9V4.5M9 9H4.5M9 9 3.75 3.75M15 9h4.5M15 9V4.5M15 9l5.25-5.25M9 15v4.5M9 15H4.5M9 15l-5.25 5.25M15 15h4.5M15 15v4.5m0-4.5 5.25 5.25" />
    </svg>
  ) : (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" className={className} aria-hidden="true">
      <path strokeLinecap="round" strokeLinejoin="round" d="M3.75 9V4.5a.75.75 0 0 1 .75-.75H9m6 0h4.5a.75.75 0 0 1 .75.75V9m0 6v4.5a.75.75 0 0 1-.75.75H15m-6 0H4.5a.75.75 0 0 1-.75-.75V15" />
    </svg>
  );
}

function PlusIcon({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.9" className={className} aria-hidden="true">
      <path strokeLinecap="round" strokeLinejoin="round" d="M12 4.5v15m7.5-7.5h-15" />
    </svg>
  );
}

function CloseIcon({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.9" className={className} aria-hidden="true">
      <path strokeLinecap="round" strokeLinejoin="round" d="M6 18 18 6M6 6l12 12" />
    </svg>
  );
}

function SendIcon({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" className={className} aria-hidden="true">
      <path strokeLinecap="round" strokeLinejoin="round" d="M6 12 3.269 3.125A59.769 59.769 0 0 1 21.485 12 59.768 59.768 0 0 1 3.27 20.875L5.999 12Zm0 0h7.5" />
    </svg>
  );
}

function SharePhoneIcon({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" className={className} aria-hidden="true">
      <path strokeLinecap="round" strokeLinejoin="round" d="M10.5 1.5H8.25A2.25 2.25 0 0 0 6 3.75v16.5a2.25 2.25 0 0 0 2.25 2.25h7.5A2.25 2.25 0 0 0 18 20.25V3.75a2.25 2.25 0 0 0-2.25-2.25H13.5m-3 0V3h3V1.5m-3 0h3m-3 18.75h3" />
    </svg>
  );
}

function TrashIcon({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" className={className} aria-hidden="true">
      <path strokeLinecap="round" strokeLinejoin="round" d="m14.74 9-.346 9m-4.788 0L9.26 9m9.968-3.21c.342.052.682.107 1.022.166m-1.022-.165L18.16 19.673a2.25 2.25 0 0 1-2.244 2.077H8.084a2.25 2.25 0 0 1-2.244-2.077L4.772 5.79m14.456 0a48.108 48.108 0 0 0-3.478-.397m-12 .562c.34-.059.68-.114 1.022-.165m0 0a48.11 48.11 0 0 1 3.478-.397m7.5 0v-.916c0-1.18-.91-2.164-2.09-2.201a51.964 51.964 0 0 0-3.32 0c-1.18.037-2.09 1.022-2.09 2.201v.916m7.5 0a48.667 48.667 0 0 0-7.5 0" />
    </svg>
  );
}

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

/** Lightweight, zero-dependency markdown renderer tuned for conversational coach cards. */
function CoachMarkdown({ text }: { text: string }) {
  const lines = text.split(/\r?\n/);
  return (
    <div className="grid gap-1.5 text-[13.5px] leading-relaxed text-zinc-200">
      {lines.map((rawLine, index) => {
        const line = rawLine.trim();
        if (!line) return <div key={index} className="h-1" />;
        if (line.startsWith("### ")) {
          return (
            <h4 key={index} className="mt-2.5 flex items-center gap-1.5 text-[13px] font-semibold tracking-tight text-emerald-300">
              <span className="h-1.5 w-1.5 rounded-full bg-emerald-300/80" />
              {line.slice(4)}
            </h4>
          );
        }
        if (line.startsWith("## ")) {
          return (
            <h3 key={index} className="mt-2.5 text-sm font-semibold text-zinc-50">
              {line.slice(3)}
            </h3>
          );
        }
        if (line.startsWith("- ") || line.startsWith("* ")) {
          const body = line.slice(2);
          const isOption =
            body.includes("선택지 1안") ||
            body.includes("선택지 2안") ||
            body.includes("Option A") ||
            body.includes("Option B");
          return (
            <div
              key={index}
              className={cn(
                "rounded-xl px-3 py-2 text-[13px] leading-relaxed",
                isOption
                  ? "border border-cyan-300/20 bg-cyan-300/[0.06] text-zinc-100"
                  : "bg-white/[0.03] text-zinc-200",
              )}
            >
              <span className="mr-1.5 text-emerald-300/80">•</span>
              {renderInlineBold(body)}
            </div>
          );
        }
        if (/^\d+\.\s/.test(line)) {
          return (
            <p key={index} className="pl-1.5 text-[13px] text-zinc-200">
              {renderInlineBold(line)}
            </p>
          );
        }
        if (line.startsWith("*") && line.endsWith("*") && !line.startsWith("**")) {
          return (
            <p key={index} className="mt-1.5 text-[11px] leading-relaxed text-zinc-500">
              {line.slice(1, -1)}
            </p>
          );
        }
        return <p key={index}>{renderInlineBold(line)}</p>;
      })}
    </div>
  );
}

function ThinkingIndicator() {
  return (
    <div className="flex items-center gap-2.5 py-2 text-xs text-emerald-200/90">
      <span className="inline-flex items-center gap-1">
        <span className="h-1.5 w-1.5 animate-bounce rounded-full bg-emerald-300 [animation-delay:-0.3s]" />
        <span className="h-1.5 w-1.5 animate-bounce rounded-full bg-emerald-300 [animation-delay:-0.15s]" />
        <span className="h-1.5 w-1.5 animate-bounce rounded-full bg-emerald-300" />
      </span>
      <span>계좌 비중·퇴직연금 한도·종목 추세를 검토하고 있어요…</span>
    </div>
  );
}

type ActiveSubpanel = "none" | "profile" | "history";

type AdvisorPopupModalProps = {
  open: boolean;
  initialPrompt?: string | null;
  onConsumeInitialPrompt?: () => void;
  onClose: () => void;
};

export function AdvisorPopupModal({ open, initialPrompt, onConsumeInitialPrompt, onClose }: AdvisorPopupModalProps) {
  const { data: profile, reload: reloadProfile } = usePortfolioResource(loadProfile);
  const { data: threads, reload: reloadThreads } = usePortfolioResource(loadThreads);
  const { data: integrations, error: integrationsError, reload: reloadIntegrations } = usePortfolioResource(loadIntegrations);
  const handleError = usePortfolioErrorHandler();

  const [activeThread, setActiveThread] = useState<AdvisorThreadDetail | null>(null);
  const [question, setQuestion] = useState("");
  const [subpanel, setSubpanel] = useState<ActiveSubpanel>("none");
  const [expanded, setExpanded] = useState(false);
  const [monthlyText, setMonthlyText] = useState("0");
  const [horizon, setHorizon] = useState<InvestorHorizon>("LONG");
  const [riskTolerance, setRiskTolerance] = useState<RiskTolerance>("BALANCED");
  const [goal, setGoal] = useState("");
  const [savingProfile, setSavingProfile] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [sharingId, setSharingId] = useState<number | null>(null);
  const [feedback, setFeedback] = useState<{ error?: string; success?: string }>({});
  const scrollEndRef = useRef<HTMLDivElement | null>(null);
  const textareaRef = useRef<HTMLTextAreaElement | null>(null);
  const autoPromptSentRef = useRef<string | null>(null);

  const coachConfigured = !!(integrations?.openai?.configured || integrations?.gemini?.configured);
  const discordConfigured = !!integrations?.discord?.configured;
  const hasGenerating = activeThread?.messages.some((m) => m.status === "GENERATING") ?? false;

  useEffect(() => {
    if (!profile) return;
    setMonthlyText(profile.monthlyContributionKrw ? String(profile.monthlyContributionKrw) : "");
    setHorizon(profile.horizon);
    setRiskTolerance(profile.riskTolerance);
    setGoal(profile.investmentGoal ?? "");
  }, [profile]);

  // Escape to close + lock body scroll on mobile viewports while sheet is open.
  useEffect(() => {
    if (!open) return;
    function onKeyDown(event: KeyboardEvent) {
      if (event.key === "Escape") onClose();
    }
    window.addEventListener("keydown", onKeyDown);
    const isMobile = window.innerWidth < 640;
    const prevOverflow = document.body.style.overflow;
    if (isMobile) {
      document.body.style.overflow = "hidden";
    }
    return () => {
      window.removeEventListener("keydown", onKeyDown);
      if (isMobile) {
        document.body.style.overflow = prevOverflow;
      }
    };
  }, [open, onClose]);

  // Auto-resize composer textarea gently up to 4 lines.
  useEffect(() => {
    const el = textareaRef.current;
    if (!el) return;
    el.style.height = "auto";
    el.style.height = `${Math.min(el.scrollHeight, 112)}px`;
  }, [question, open]);

  // Auto-run contextual holding prompt when opened from a specific stock row/insight modal.
  useEffect(() => {
    if (!open || !initialPrompt || autoPromptSentRef.current === initialPrompt) return;
    autoPromptSentRef.current = initialPrompt;
    onConsumeInitialPrompt?.();
    setSubpanel("none");
    if (coachConfigured) {
      void sendQuestion(initialPrompt, null);
    } else {
      setQuestion(initialPrompt);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open, initialPrompt, coachConfigured]);

  useEffect(() => {
    if (!open) {
      autoPromptSentRef.current = null;
      setSubpanel("none");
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
      scrollEndRef.current?.scrollIntoView({ behavior: "smooth", block: "nearest" });
    }
  }, [open, activeThread?.messages.length, hasGenerating]);

  async function sendQuestion(promptText: string, threadId: number | null) {
    const trimmed = promptText.trim();
    if (!trimmed) return;
    setSubmitting(true);
    setFeedback({});
    setSubpanel("none");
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

  async function handleOpenThread(threadId: number) {
    setFeedback({});
    try {
      const loaded = await portfolioApi.getAdvisorThread(threadId);
      setActiveThread(loaded);
      setSubpanel("none");
    } catch (err) {
      setFeedback({ error: handleError(err) });
    }
  }

  async function handleDeleteThread(threadId: number) {
    if (!window.confirm("이 상담 대화를 삭제할까요?")) return;
    try {
      await portfolioApi.deleteAdvisorThread(threadId);
      if (activeThread?.id === threadId) {
        setActiveThread(null);
      }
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
      setSubpanel("none");
      setFeedback({ success: "투자 프로필을 저장했습니다. 다음 조언부터 반영됩니다." });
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
      setFeedback({ success: "코치 조언을 내 핸드폰 Discord로 전송했습니다." });
    } catch (err) {
      setFeedback({ error: handleError(err) });
    } finally {
      setSharingId(null);
    }
  }

  function toggleSubpanel(target: ActiveSubpanel) {
    setSubpanel((prev) => (prev === target ? "none" : target));
  }

  if (!open) return null;

  const ctx = profile?.contextSummary;
  const threadCount = threads?.length ?? 0;

  return (
    <div
      className="animate-coach-backdrop sheet-viewport fixed inset-0 z-[60] flex items-end justify-center bg-black/55 backdrop-blur-[3px] sm:items-end sm:justify-end sm:bg-black/30 sm:p-5 sm:backdrop-blur-[2px]"
      role="dialog"
      aria-modal="true"
      aria-label="전담 AI 투자 코치"
      onClick={onClose}
    >
      <div
        className={cn(
          "animate-coach-panel relative flex w-full flex-col overflow-hidden border border-white/[0.12] bg-surface-950 shadow-[0_24px_80px_-16px_rgba(0,0,0,0.9),0_0_0_1px_rgba(52,211,153,0.08)] transition-[width,height] duration-300 ease-out",
          "h-[88dvh] rounded-t-3xl sm:rounded-2xl",
          expanded
            ? "sm:h-[min(780px,calc(100dvh-2.5rem))] sm:w-[min(680px,calc(100vw-2.5rem))]"
            : "sm:h-[min(660px,calc(100dvh-2.5rem))] sm:w-[min(440px,calc(100vw-2.5rem))]",
        )}
        onClick={(event) => event.stopPropagation()}
      >
        {/* Subtle top ambient emerald sheen */}
        <div
          aria-hidden="true"
          className="pointer-events-none absolute inset-x-0 top-0 h-28 bg-gradient-to-b from-emerald-400/[0.08] via-cyan-400/[0.02] to-transparent"
        />

        {/* Mobile bottom-sheet drag indicator */}
        <div className="flex justify-center pt-2.5 sm:hidden" aria-hidden="true">
          <span className="h-1 w-10 rounded-full bg-white/20" />
        </div>

        {/* Minimal, Airy Header */}
        <header className="relative z-10 flex items-center justify-between gap-2 px-4 pb-3 pt-2.5 sm:px-5 sm:pt-4">
          <div className="flex min-w-0 items-center gap-2.5">
            <div className="flex h-8 w-8 shrink-0 items-center justify-center rounded-xl border border-emerald-300/25 bg-gradient-to-br from-emerald-300/20 to-cyan-300/10 text-emerald-200 shadow-inner">
              <SparkIcon className="h-4 w-4" />
            </div>
            <div className="min-w-0">
              <div className="flex items-center gap-2">
                <h2 className="truncate text-sm font-semibold tracking-tight text-zinc-50">AI 투자 코치</h2>
                <span className="inline-flex items-center gap-1 rounded-full bg-emerald-400/10 px-1.5 py-0.5 text-[10px] font-medium text-emerald-300">
                  <span className="h-1.5 w-1.5 rounded-full bg-emerald-400" />
                  계좌 연동
                </span>
              </div>
              <p className="truncate text-[11px] text-zinc-400">
                {activeThread ? activeThread.title : "ISA · 퇴직연금 비중과 평단 기반 1:1 상담"}
              </p>
            </div>
          </div>

          <div className="flex shrink-0 items-center gap-1">
            {activeThread ? (
              <button
                type="button"
                title="새 상담 시작"
                aria-label="새 상담 시작"
                onClick={() => {
                  setActiveThread(null);
                  setSubpanel("none");
                  setFeedback({});
                }}
                className="flex h-8 w-8 items-center justify-center rounded-lg text-zinc-400 transition hover:bg-white/[0.07] hover:text-zinc-100"
              >
                <PlusIcon className="h-4 w-4" />
              </button>
            ) : null}

            <button
              type="button"
              title="상담 내역"
              aria-label="상담 내역"
              onClick={() => toggleSubpanel("history")}
              className={cn(
                "relative flex h-8 w-8 items-center justify-center rounded-lg transition",
                subpanel === "history"
                  ? "bg-emerald-300/15 text-emerald-200"
                  : "text-zinc-400 hover:bg-white/[0.07] hover:text-zinc-100",
              )}
            >
              <HistoryIcon className="h-4 w-4" />
              {threadCount > 0 ? (
                <span className="absolute right-1 top-1 flex h-3.5 min-w-[14px] items-center justify-center rounded-full bg-white/15 px-1 font-mono text-[9px] text-zinc-200">
                  {threadCount > 9 ? "9+" : threadCount}
                </span>
              ) : null}
            </button>

            <button
              type="button"
              title="내 투자 프로필"
              aria-label="내 투자 프로필"
              onClick={() => toggleSubpanel("profile")}
              className={cn(
                "flex h-8 w-8 items-center justify-center rounded-lg transition",
                subpanel === "profile"
                  ? "bg-emerald-300/15 text-emerald-200"
                  : "text-zinc-400 hover:bg-white/[0.07] hover:text-zinc-100",
              )}
            >
              <SlidersIcon className="h-4 w-4" />
            </button>

            <button
              type="button"
              title={expanded ? "기본 크기" : "넓게 보기"}
              aria-label={expanded ? "기본 크기" : "넓게 보기"}
              onClick={() => setExpanded((v) => !v)}
              className="hidden h-8 w-8 items-center justify-center rounded-lg text-zinc-400 transition hover:bg-white/[0.07] hover:text-zinc-100 sm:flex"
            >
              <ExpandIcon expanded={expanded} className="h-4 w-4" />
            </button>

            <button
              type="button"
              title="닫기 (ESC)"
              aria-label="닫기"
              onClick={onClose}
              className="flex h-8 w-8 items-center justify-center rounded-lg text-zinc-400 transition hover:bg-white/[0.07] hover:text-zinc-100"
            >
              <CloseIcon className="h-4 w-4" />
            </button>
          </div>
        </header>

        {/* Slim Horizontally-Scrollable Context Strip */}
        {ctx ? (
          <div className="no-scrollbar relative z-10 flex items-center gap-1.5 overflow-x-auto border-y border-white/[0.07] bg-white/[0.02] px-4 py-2 text-[11px] sm:px-5">
            <span className="shrink-0 rounded-full bg-white/[0.05] px-2.5 py-0.5 font-mono text-zinc-200">
              순자산 {formatKrw(ctx.netWorthKrw)}
            </span>
            {ctx.usExposurePct != null ? (
              <span className="shrink-0 rounded-full bg-white/[0.05] px-2.5 py-0.5 text-zinc-300">
                미국 {formatPercent(ctx.usExposurePct).replace("+", "")}
              </span>
            ) : null}
            {ctx.dcRiskAssetPct != null ? (
              <span
                className={cn(
                  "shrink-0 rounded-full border px-2.5 py-0.5 font-mono",
                  ctx.dcRiskLimitWarning
                    ? "border-amber-300/35 bg-amber-400/10 text-amber-200"
                    : "border-transparent bg-white/[0.05] text-zinc-300",
                )}
                title={`퇴직연금(DC/IRP) 위험자산 ${ctx.dcRiskAssetPct}% (법정 한도 70% 이하 · 안전자산 30% 이상 필요)`}
              >
                DC 위험 {Math.round(ctx.dcRiskAssetPct)}%/70%
              </span>
            ) : null}
            <button
              type="button"
              onClick={() => toggleSubpanel("profile")}
              className="shrink-0 rounded-full bg-white/[0.04] px-2.5 py-0.5 text-zinc-400 transition hover:bg-white/[0.08] hover:text-zinc-200"
            >
              월 {profile?.monthlyContributionKrw ? formatKrw(profile.monthlyContributionKrw) : "여력 설정"} ·{" "}
              {horizonLabels[profile?.horizon ?? "LONG"].split(" ")[0]}
            </button>
          </div>
        ) : (
          <div className="border-b border-white/[0.07]" />
        )}

        {/* Collapsible History Subpanel */}
        {subpanel === "history" ? (
          <div className="coach-scroll max-h-60 overflow-y-auto border-b border-white/10 bg-surface-900/95 px-4 py-3 sm:px-5">
            <div className="mb-2 flex items-center justify-between">
              <span className="text-xs font-medium text-zinc-300">지난 상담 내역</span>
              <button
                type="button"
                onClick={() => {
                  setActiveThread(null);
                  setSubpanel("none");
                }}
                className="text-[11px] font-medium text-emerald-300 hover:text-emerald-200"
              >
                + 새 상담
              </button>
            </div>
            {threads && threads.length > 0 ? (
              <div className="grid gap-1">
                {threads.map((t) => {
                  const selected = activeThread?.id === t.id;
                  return (
                    <div
                      key={t.id}
                      className={cn(
                        "group flex items-center justify-between gap-2 rounded-xl px-2.5 py-2 text-xs transition",
                        selected ? "bg-emerald-300/[0.12] text-emerald-100" : "text-zinc-300 hover:bg-white/[0.05]",
                      )}
                    >
                      <button
                        type="button"
                        onClick={() => void handleOpenThread(t.id)}
                        className="flex min-w-0 flex-1 items-center gap-2 text-left"
                      >
                        <span className="shrink-0 font-mono text-[10px] text-zinc-500">{t.updatedAt.slice(5, 10)}</span>
                        <span className="truncate">{t.title}</span>
                      </button>
                      <button
                        type="button"
                        title="삭제"
                        aria-label="대화 삭제"
                        onClick={() => void handleDeleteThread(t.id)}
                        className="shrink-0 rounded-md p-1 text-zinc-500 opacity-70 transition hover:bg-rose-400/15 hover:text-rose-300 group-hover:opacity-100"
                      >
                        <TrashIcon className="h-3.5 w-3.5" />
                      </button>
                    </div>
                  );
                })}
              </div>
            ) : (
              <p className="py-4 text-center text-xs text-zinc-500">아직 저장된 상담 내역이 없습니다.</p>
            )}
          </div>
        ) : null}

        {/* Collapsible Investor Profile Subpanel */}
        {subpanel === "profile" ? (
          <form onSubmit={handleSaveProfile} className="grid gap-3 border-b border-white/10 bg-surface-900/95 px-4 py-4 sm:px-5">
            <div className="flex items-center justify-between">
              <p className="text-xs font-medium text-emerald-200">내 투자 프로필 (코치 조언 기준)</p>
              <button
                type="button"
                onClick={() => setSubpanel("none")}
                className="text-[11px] text-zinc-400 hover:text-zinc-200"
              >
                접기
              </button>
            </div>
            <div className="grid gap-2.5 sm:grid-cols-3">
              <Field label="월 투자 여력 (원)">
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
            <Field label="현재 고민 / 투자 원칙">
              <TextArea
                rows={2}
                maxLength={500}
                value={goal}
                onChange={(e) => setGoal(e.target.value)}
                placeholder="예: 미국 S&P500 중심으로 적립하되, ISA 현대차 손실 대응 고민 중"
              />
            </Field>
            <div className="flex justify-end gap-2">
              <ActionButton variant="ghost" onClick={() => setSubpanel("none")}>
                취소
              </ActionButton>
              <ActionButton type="submit" variant="primary" disabled={savingProfile}>
                {savingProfile ? "저장 중…" : "저장"}
              </ActionButton>
            </div>
          </form>
        ) : null}

        {/* Scrollable Conversation Area */}
        <div className="coach-scroll min-h-0 flex-1 overflow-y-auto overscroll-contain px-4 py-4 sm:px-5">
          <div className="grid gap-3.5">
            <FormMessage error={feedback.error} success={feedback.success} />

            {/* Not knowing the state is not the same as having no key. */}
            {!integrations && integrationsError ? (
              <div className="rounded-2xl border border-amber-300/25 bg-amber-400/10 p-3.5 text-xs leading-relaxed text-amber-200">
                서버에서 AI 연결 상태를 받지 못했습니다. 서버를 업데이트하는 중일 수 있으니 잠시 뒤 다시 시도해 주세요.{" "}
                <button type="button" onClick={() => void reloadIntegrations()} className="min-h-9 font-medium underline hover:text-amber-100">
                  다시 시도
                </button>
              </div>
            ) : null}
            {integrations && !coachConfigured ? (
              <div className="rounded-2xl border border-amber-300/25 bg-amber-400/10 p-3.5 text-xs leading-relaxed text-amber-200">
                `OPENAI_API_KEY`나 `GEMINI_API_KEY`가 설정되어 있지 않아 AI 코치 응답을 생성할 수 없습니다. 키를 등록한 뒤 이용해 주세요.
              </div>
            ) : null}

            {/* Warm Welcome & Coaching Suggestion Cards (Fresh Chat) */}
            {!activeThread ? (
              <div className="grid gap-3">
                <div className="rounded-2xl rounded-tl-sm border border-white/[0.08] bg-surface-900/80 p-3.5 text-[13px] leading-relaxed text-zinc-300">
                  안녕하세요! 현재 보유 중인 계좌 비중, 통합 평단가, 퇴직연금 안전자산 비율을 모두 보고 있어요.
                  <span className="mt-1 block text-zinc-400">아래 주제를 고르거나 궁금한 점을 편하게 물어보세요.</span>
                </div>

                <div className={cn("grid gap-2", expanded ? "sm:grid-cols-2" : "grid-cols-1")}>
                  {QUICK_PROMPTS.map((preset) => (
                    <button
                      key={preset.title}
                      type="button"
                      disabled={!coachConfigured || submitting}
                      onClick={() => void sendQuestion(preset.question, null)}
                      className="group flex items-center justify-between gap-3 rounded-xl border border-white/[0.08] bg-white/[0.025] px-3.5 py-2.5 text-left transition hover:border-emerald-300/35 hover:bg-emerald-300/[0.06] disabled:opacity-50"
                    >
                      <div className="min-w-0">
                        <p className="text-[13px] font-medium text-zinc-100 group-hover:text-emerald-100">{preset.title}</p>
                        <p className="mt-0.5 truncate text-[11px] text-zinc-400">{preset.subtitle}</p>
                      </div>
                      <span className="shrink-0 text-xs text-zinc-500 transition group-hover:translate-x-0.5 group-hover:text-emerald-300">
                        →
                      </span>
                    </button>
                  ))}
                </div>
              </div>
            ) : null}

            {/* Conversation Bubbles */}
            {activeThread?.messages.map((msg) =>
              msg.role === "USER" ? (
                <div key={msg.id} className="flex justify-end">
                  <div className="max-w-[85%] rounded-2xl rounded-br-sm border border-emerald-300/20 bg-emerald-400/[0.12] px-3.5 py-2.5 text-[13.5px] leading-relaxed text-zinc-50 shadow-sm">
                    <p className="whitespace-pre-wrap">{msg.contentMarkdown}</p>
                  </div>
                </div>
              ) : (
                <div key={msg.id} className="flex items-start gap-2.5">
                  <div className="mt-0.5 hidden h-6 w-6 shrink-0 items-center justify-center rounded-lg border border-emerald-300/20 bg-emerald-300/10 text-emerald-200 sm:flex">
                    <SparkIcon className="h-3.5 w-3.5" />
                  </div>
                  <div className="min-w-0 flex-1 rounded-2xl rounded-tl-sm border border-white/[0.08] bg-surface-900/85 px-4 py-3.5">
                    {msg.status === "GENERATING" ? (
                      <ThinkingIndicator />
                    ) : msg.status === "FAILED" ? (
                      <p className="text-xs text-rose-300">
                        답변을 생성하지 못했어요: {msg.errorMessage ?? "잠시 후 다시 시도해 주세요."}
                      </p>
                    ) : (
                      <>
                        <CoachMarkdown text={msg.contentMarkdown} />
                        <div className="mt-3 flex flex-wrap items-center justify-between gap-2 border-t border-white/[0.07] pt-2.5">
                          <span className="font-mono text-[10px] text-zinc-500">{msg.modelName ?? "AI Coach"}</span>
                          {discordConfigured ? (
                            <button
                              type="button"
                              disabled={sharingId === msg.id}
                              onClick={() => void handleShareDiscord(msg.id)}
                              className="inline-flex items-center gap-1.5 rounded-full border border-white/10 bg-white/[0.04] px-2.5 py-1 text-[11px] font-medium text-zinc-300 transition hover:border-cyan-300/40 hover:bg-cyan-300/10 hover:text-cyan-100 disabled:opacity-50"
                            >
                              <SharePhoneIcon className="h-3.5 w-3.5" />
                              {sharingId === msg.id ? "전송 중…" : "Discord로 보내기"}
                            </button>
                          ) : null}
                        </div>
                      </>
                    )}
                  </div>
                </div>
              ),
            )}
            <div ref={scrollEndRef} />
          </div>
        </div>

        {/* Integrated Rounded Pill Composer */}
        <form
          onSubmit={(e) => {
            e.preventDefault();
            void sendQuestion(question, activeThread?.id ?? null);
          }}
          className="border-t border-white/[0.07] bg-surface-950/90 px-3.5 pb-[max(0.875rem,env(safe-area-inset-bottom))] pt-3 sm:px-4 sm:pb-3.5"
        >
          <div className="flex items-end gap-2 rounded-2xl border border-white/[0.1] bg-white/[0.04] px-3 py-2 transition focus-within:border-emerald-300/40 focus-within:bg-white/[0.06]">
            <textarea
              ref={textareaRef}
              rows={1}
              maxLength={1500}
              disabled={!coachConfigured || submitting || hasGenerating}
              value={question}
              onChange={(e) => setQuestion(e.target.value)}
              onKeyDown={(e) => {
                // Enter that finishes a Korean syllable is not a send. Safari reports it only as keyCode 229.
                if (e.nativeEvent.isComposing || e.keyCode === 229) return;
                if (e.key === "Enter" && !e.shiftKey) {
                  e.preventDefault();
                  if (question.trim() && !submitting && !hasGenerating && coachConfigured) {
                    void sendQuestion(question, activeThread?.id ?? null);
                  }
                }
              }}
              placeholder={
                activeThread
                  ? "이어서 궁금한 점을 물어보세요…"
                  : "예: 현대차 평단 56만원인데 추가 매수할까요?"
              }
              className="max-h-28 min-h-[24px] flex-1 resize-none bg-transparent py-1 text-base sm:text-[13.5px] leading-relaxed text-zinc-100 placeholder:text-zinc-500 focus:outline-none disabled:opacity-50"
            />
            <button
              type="submit"
              aria-label="질문 보내기"
              disabled={!coachConfigured || submitting || hasGenerating || !question.trim()}
              className="flex h-8 w-8 shrink-0 items-center justify-center rounded-xl bg-emerald-300 text-surface-950 shadow-sm transition hover:bg-emerald-200 active:scale-95 disabled:bg-white/10 disabled:text-zinc-500"
            >
              <SendIcon className="h-4 w-4" />
            </button>
          </div>
          <p className="mt-1.5 hidden px-1 text-[10px] text-zinc-500 sm:block">
            Enter 전송 · Shift+Enter 줄바꿈 · 개인 판단 참고용 코칭
          </p>
        </form>
      </div>
    </div>
  );
}
