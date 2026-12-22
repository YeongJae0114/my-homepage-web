import { usePortfolioResource } from "../../hooks/usePortfolioResource";
import { portfolioApi, type AiState, type SourceStatus } from "../../services/portfolioApi";
import { FormMessage, Panel } from "./fields";

const loadIntegrations = () => portfolioApi.getIntegrations();

export function AiStatusPanel() {
  const { data, error } = usePortfolioResource(loadIntegrations);
  return (
    <Panel title="AI 상태" description="이번 달 사용량이 부족해지면 Discord로 알려 드립니다.">
      <FormMessage error={error} />
      {data ? (
        <ul className="grid gap-3 sm:grid-cols-2">
          <AiStatusLine name="Gemini" role="브리핑·리포트·잔고 캡처" missing="키 미설정" source={data.gemini} state={data.aiStatus?.gemini} />
          <AiStatusLine name="GPT" role="투자 코치" missing="키 미설정 · Gemini가 대신 답변" source={data.openai} state={data.aiStatus?.openai} />
        </ul>
      ) : null}
    </Panel>
  );
}

type AiStatusLineProps = { name: string; role: string; missing: string; source?: SourceStatus | null; state?: AiState };

function AiStatusLine({ name, role, missing, source, state }: AiStatusLineProps) {
  const failure = source?.lastResult?.startsWith("실패") ? source.lastResult : null;
  const [label, dot] = !source?.configured
    ? [missing, "bg-zinc-600"]
    : state === "STOPPED"
      ? ["이번 달 사용 끝 · 다음 달 1일 재개", "bg-rose-400"]
      : failure
        ? ["최근 호출 실패", "bg-rose-400"]
        : state === "LOW"
          ? ["곧 부족 · 저렴한 모델 사용 중", "bg-amber-300"]
          : ["정상", "bg-emerald-300"];
  return (
    <li className="rounded-md border border-white/10 px-4 py-3 text-sm">
      <p className="flex items-center gap-2 font-medium text-zinc-100">
        <span aria-hidden="true" className={`h-2 w-2 shrink-0 rounded-full ${dot}`} />
        {name}: {label}
      </p>
      <p className="mt-1 text-xs text-zinc-500">{failure && state !== "STOPPED" ? failure : role}</p>
    </li>
  );
}
