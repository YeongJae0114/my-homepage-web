import { useEffect, useState } from "react";
import { cn } from "../../utils/cn";
import { AccountsPanel } from "./AccountsPanel";
import { AiStatusPanel } from "./AiStatusPanel";
import { AlertsPanel } from "./AlertsPanel";
import { ExportPanel } from "./ExportPanel";
import { InstrumentsPanel } from "./InstrumentsPanel";
import { MarketDataPanel } from "./MarketDataPanel";
import { EventSourcesPanel } from "./StockEventOverview";

export type SettingsSection = "alerts" | "accounts" | "instruments" | "market" | "export" | "ai";

const sections: { id: SettingsSection; label: string }[] = [
  { id: "alerts", label: "🔔 Discord 알림" },
  { id: "accounts", label: "🏦 계좌 관리" },
  { id: "instruments", label: "🏷️ 종목 마스터" },
  { id: "market", label: "🔄 시세·환율·연동" },
  { id: "export", label: "📄 내 데이터 내보내기" },
  { id: "ai", label: "🤖 AI 상태" },
];

type SettingsHubPanelProps = {
  initialSection?: SettingsSection;
  initialAlertInstrumentId?: number | null;
  onAddTransaction: (accountId: number) => void;
};

export function SettingsHubPanel({
  initialSection = "alerts",
  initialAlertInstrumentId = null,
  onAddTransaction,
}: SettingsHubPanelProps) {
  const [section, setSection] = useState<SettingsSection>(initialSection);

  useEffect(() => {
    setSection(initialSection);
  }, [initialSection]);

  return (
    <div className="grid gap-4 sm:gap-6">
      <div className="grid grid-cols-2 gap-1.5 rounded-xl border border-white/10 bg-white/[0.02] p-1.5 sm:flex sm:flex-wrap">
        {sections.map((item) => (
          <button
            key={item.id}
            type="button"
            onClick={() => setSection(item.id)}
            className={cn(
              "min-h-10 rounded-lg px-3 py-2 text-center text-xs font-medium transition sm:min-h-0 sm:rounded-md sm:text-sm",
              section === item.id
                ? "bg-white/10 text-emerald-100 shadow-sm"
                : "text-zinc-400 hover:bg-white/[0.04] hover:text-zinc-100",
            )}
          >
            {item.label}
          </button>
        ))}
      </div>

      {section === "alerts" ? <AlertsPanel initialInstrumentId={initialAlertInstrumentId} /> : null}
      {section === "accounts" ? <AccountsPanel onAddTransaction={onAddTransaction} /> : null}
      {section === "instruments" ? <InstrumentsPanel /> : null}
      {section === "market" ? (
        <>
          <MarketDataPanel />
          <EventSourcesPanel />
        </>
      ) : null}
      {section === "export" ? <ExportPanel /> : null}
      {section === "ai" ? <AiStatusPanel /> : null}
    </div>
  );
}
