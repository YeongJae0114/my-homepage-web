import { useState } from "react";
import { usePortfolioErrorHandler } from "../../hooks/usePortfolioResource";
import { portfolioApi, type ExportKind } from "../../services/portfolioApi";
import { downloadBlob } from "../../utils/download";
import { ActionButton, FormMessage, Panel } from "./fields";

const files: { kind: ExportKind; filename: string; label: string; description: string }[] = [
  {
    kind: "analysis",
    filename: "portfolio-analysis",
    label: "내 종목 분석 PDF",
    description: "읽기용. 보유 종목마다 지금 비싼 편인지, 시장보다 잘했는지, 왜 샀는지. 종목이 많으면 조금 걸립니다.",
  },
  {
    kind: "portfolio",
    filename: "portfolio-data",
    label: "내 투자 데이터 PDF",
    description: "AI 분석용. 계좌, 종목, 거래 전체, 보유 현황, 수익률, 일별 자산 기록, 환율, 목표와 메모",
  },
  {
    kind: "prices",
    filename: "portfolio-prices",
    label: "시세 이력 PDF",
    description: "AI 분석용. 등록한 모든 종목의 일별 시세. 양이 많아 파일을 나눴습니다.",
  },
];

export function ExportPanel() {
  const handleError = usePortfolioErrorHandler();
  const [busy, setBusy] = useState<ExportKind | null>(null);
  const [message, setMessage] = useState<{ error?: string; success?: string }>({});

  async function download(kind: ExportKind, filename: string) {
    setBusy(kind);
    setMessage({});
    try {
      const date = new Date().toLocaleDateString("sv-SE", { timeZone: "Asia/Seoul" });
      downloadBlob(await portfolioApi.exportPdf(kind), `${filename}-${date}.pdf`);
      setMessage({ success: "PDF를 만들었습니다. 다운로드 폴더를 확인하세요." });
    } catch (error) {
      setMessage({ error: handleError(error) });
    } finally {
      setBusy(null);
    }
  }

  return (
    <Panel
      title="내 데이터 내보내기"
      description="종목 분석은 읽기 쉽게 정리한 파일이고, 나머지는 저장된 값을 반올림 없이 담은 파일입니다."
    >
      <div className="grid gap-3 sm:grid-cols-3">
        {files.map(({ kind, filename, label, description }) => (
          <div key={kind} className="grid content-between gap-3 rounded-lg border border-white/10 p-4">
            <p className="text-sm text-zinc-400">{description}</p>
            <ActionButton disabled={busy !== null} onClick={() => void download(kind, filename)}>
              {busy === kind ? "만드는 중…" : label}
            </ActionButton>
          </div>
        ))}
      </div>
      <p className="my-3 text-xs text-zinc-500">
        기관명과 계좌번호는 넣지 않습니다. 계좌 이름, 메모, 금액은 그대로 들어가니 다른 곳에 올릴 때 확인하세요.
      </p>
      <FormMessage error={message.error} success={message.success} />
    </Panel>
  );
}
