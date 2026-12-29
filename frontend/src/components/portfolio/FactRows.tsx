import type { ReportFact } from "../../services/portfolioApi";

/** Fixed explanations, matched by how the label starts because some labels carry a date or an index name. */
const MEANINGS: [string, string][] = [
  ["현재가", "가장 최근에 거래된 가격입니다."],
  ["등락", "1일, 5일, 20일, 60일 전 가격보다 얼마나 오르내렸는지입니다. 날짜는 주식 시장이 열린 날만 셉니다."],
  ["20일 평균 대비", "최근 20거래일(약 한 달) 평균 가격과 지금 가격의 차이입니다. 크게 플러스면 짧은 기간에 많이 오른 것이고, 크게 마이너스면 많이 내린 것입니다."],
  ["60일 가격 범위", "최근 60거래일(약 석 달) 동안 가장 쌌던 가격과 가장 비쌌던 가격입니다."],
  ["60일 최고가 대비", "최근 석 달 중 가장 비쌌던 가격에서 얼마나 내려왔는지입니다. 0%에 가까우면 최고가 근처입니다."],
  ["시장 대비", "같은 기간에 시장 전체보다 몇 %p 더 올랐는지입니다. 플러스면 시장보다 잘한 것입니다."],
  ["52주 가격 범위", "최근 1년 동안 가장 쌌던 가격과 가장 비쌌던 가격입니다."],
  ["52주 위치", "최근 1년 최저가를 0, 최고가를 100으로 봤을 때 지금 위치입니다. 높다고 꼭 비싼 것은 아닙니다."],
  ["이익 대비 주가", "주가가 회사가 1년에 버는 이익(1주 기준)의 몇 배인지입니다. 20배면 지금 이익으로 20년 치라는 뜻입니다. 빨리 크는 회사는 높은 편이라 같은 업종끼리 비교합니다."],
  ["자산 대비 주가", "주가가 회사 순자산(가진 것에서 빚을 뺀 것, 1주 기준)의 몇 배인지입니다. 공장이 많은 회사는 낮고, 기술 회사는 높은 편입니다."],
  ["거래량", "오늘 사고판 양이 최근 20거래일 평균의 몇 배인지입니다. 평소보다 많으면 관심이 몰렸다는 뜻이며, 오르는 쪽인지 내리는 쪽인지는 등락과 함께 봐야 합니다."],
  ["순매수", "그날 산 양에서 판 양을 뺀 것입니다. 플러스면 더 많이 샀고, 마이너스면 더 많이 팔았습니다."],
  ["유의사항", "거래소나 증권사가 조심하라고 표시한 내용입니다."],
  ["장기 가격 위치", "그 기간의 최저가를 0, 최고가를 100으로 봤을 때 지금 위치입니다."],
  ["장기 등락", "그 기간이 시작될 때 샀다면 지금 몇 % 오르거나 내렸는지입니다. 배당은 빼고 계산합니다."],
  ["1년 최대 하락폭", "최근 1년 안에서 가장 비쌀 때 사서 가장 쌀 때까지 들고 있었다면 본 손실입니다. 클수록 버티기 힘든 주식입니다."],
  ["하루 평균 움직임", "하루에 보통 몇 % 오르거나 내리는지입니다. 시장보다 크면 그만큼 출렁임이 큽니다."],
  ["내 수익률 구성", "내 수익률 중 주가가 올라서 번 부분과 환율이 변해서 번 부분입니다."],
];

/** Figures as rows. A row with a known term opens to say what the term means. */
export function FactRows({ facts }: { facts: ReportFact[] }) {
  return (
    <div className="divide-y divide-white/5 text-xs">
      {facts.map(({ label, value }) => {
        const meaning = MEANINGS.find(([start]) => label.startsWith(start))?.[1];
        const row = (
          <>
            <span className="min-w-0 text-zinc-400 [overflow-wrap:anywhere]">
              {label}
              {meaning ? <span aria-hidden="true" className="ml-1 inline-block text-zinc-500 transition group-open:rotate-180">▾</span> : null}
            </span>
            <span className="max-w-[60%] shrink-0 break-keep text-right tabular-nums text-zinc-100">{value}</span>
          </>
        );
        return meaning ? (
          <details key={label} className="group">
            <summary className="flex min-h-9 cursor-pointer list-none items-center justify-between gap-x-3 py-1.5 [&::-webkit-details-marker]:hidden">{row}</summary>
            <p className="pb-2.5 text-[13px] leading-relaxed text-zinc-300">{meaning}</p>
          </details>
        ) : (
          <div key={label} className="flex min-h-9 items-center justify-between gap-x-3 py-1.5">{row}</div>
        );
      })}
    </div>
  );
}
