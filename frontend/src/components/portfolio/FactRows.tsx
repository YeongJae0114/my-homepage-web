import type { ReportFact } from "../../services/portfolioApi";

/** Fixed explanations, matched by how the label starts because some labels carry a date or an index name. */
const MEANINGS: [string, string][] = [
  ["현재가", "마지막 거래 가격"],
  ["등락", "1·5·20·60거래일 전 가격과 비교"],
  ["20일 평균 대비", "최근 한 달 평균 가격과의 차이. 크게 +면 단기 급등, 크게 -면 단기 급락"],
  ["60일 가격 범위", "최근 석 달 최저가 ~ 최고가"],
  ["60일 최고가 대비", "석 달 최고가에서 내려온 정도. 0%에 가까우면 최고가 근처"],
  ["시장 대비", "같은 기간 지수보다 더 오른 정도. +면 시장보다 잘함"],
  ["52주 가격 범위", "최근 1년 최저가 ~ 최고가"],
  ["52주 위치", "1년 최저가 0, 최고가 100일 때 지금 위치"],
  ["이익 대비 주가", "주가 ÷ 1주당 1년 이익. 20배 = 지금 이익으로 20년 치. 같은 업종끼리 비교"],
  ["자산 대비 주가", "주가 ÷ 1주당 순자산(자산 - 빚). 공장 많은 회사는 낮고 기술 회사는 높은 편"],
  ["이익수익률", "1주당 1년 이익 ÷ 주가. 국채 금리보다 낮으면 앞으로 이익이 늘 것을 기대한 가격"],
  ["미국 기준금리", "미국 중앙은행이 정하는 금리. 오르면 주식에는 보통 부담"],
  ["미국 국채 10년물", "안전한 투자의 수익률. 높을수록 주식, 특히 성장주의 매력이 줄어듦"],
  ["거래량", "오늘 거래량 ÷ 20일 평균. 크면 관심이 몰린 것. 방향은 등락과 함께"],
  ["순매수", "산 양 - 판 양. +면 더 많이 삼"],
  ["유의사항", "거래소·증권사의 주의 표시"],
  ["장기 가격 위치", "그 기간 최저가 0, 최고가 100일 때 지금 위치"],
  ["장기 등락", "그 기간 처음에 샀을 때의 수익률. 배당 제외"],
  ["1년 최대 하락폭", "1년 안에서 고점에 사서 저점까지 들고 있었을 때의 손실"],
  ["하루 평균 움직임", "하루에 보통 오르내리는 폭. 지수보다 크면 그만큼 출렁임"],
  ["내 수익률 구성", "수익률 중 주가로 번 부분과 환율로 번 부분"],
];

/** Marks a word that opens its meaning. Goes inside the summary of a details element with the class "group". */
export function QuestionMark() {
  return (
    <span
      aria-hidden="true"
      className="ml-1.5 inline-flex h-4 w-4 items-center justify-center rounded-full border border-white/20 align-middle text-[10px] leading-none text-zinc-400 transition group-open:border-emerald-300/50 group-open:text-emerald-200"
    >
      ?
    </span>
  );
}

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
              {meaning ? <QuestionMark /> : null}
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
