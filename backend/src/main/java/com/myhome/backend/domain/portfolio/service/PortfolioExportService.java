package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.dto.PortfolioNumbers;
import com.myhome.backend.domain.portfolio.entity.Account;
import com.myhome.backend.domain.portfolio.entity.Account.AccountType;
import com.myhome.backend.domain.portfolio.entity.AlertRule;
import com.myhome.backend.domain.portfolio.entity.FxRate;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.InvestorProfile;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction;
import com.myhome.backend.domain.portfolio.entity.ManualValuation;
import com.myhome.backend.domain.portfolio.entity.PortfolioSnapshot;
import com.myhome.backend.domain.portfolio.entity.Price;
import com.myhome.backend.domain.portfolio.repository.AccountRepository;
import com.myhome.backend.domain.portfolio.repository.AlertRuleRepository;
import com.myhome.backend.domain.portfolio.repository.FxRateRepository;
import com.myhome.backend.domain.portfolio.repository.InstrumentRepository;
import com.myhome.backend.domain.portfolio.repository.InvestorProfileRepository;
import com.myhome.backend.domain.portfolio.repository.LedgerTransactionRepository;
import com.myhome.backend.domain.portfolio.repository.ManualValuationRepository;
import com.myhome.backend.domain.portfolio.repository.PortfolioSnapshotRepository;
import com.myhome.backend.domain.portfolio.repository.PriceRepository;
import com.myhome.backend.domain.portfolio.service.ExportPdf.Export;
import com.myhome.backend.domain.portfolio.service.ExportPdf.Section;
import com.myhome.backend.domain.portfolio.service.HoldingsCalculator.PositionKey;
import com.myhome.backend.domain.portfolio.service.PortfolioValuator.HoldingValue;
import com.myhome.backend.domain.portfolio.service.PortfolioValuator.Inputs;
import com.myhome.backend.domain.portfolio.service.PortfolioValuator.Result;
import com.myhome.backend.domain.portfolio.service.ReturnCalculator.CashFlow;
import com.myhome.backend.domain.portfolio.service.ReturnCalculator.Xirr;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

/**
 * Collects everything stored about the owner's investments for analysis elsewhere. Stored values keep every digit and
 * calculated values are taken before display rounding. One REPEATABLE READ transaction, so a price update that runs
 * at the same time cannot mix two moments. Left out on purpose: institution, account number, tokens and AI texts.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class PortfolioExportService {

	private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
	private static final String NONE = "없음";

	private final PortfolioDataLoader dataLoader;
	private final AccountRepository accountRepository;
	private final InstrumentRepository instrumentRepository;
	private final LedgerTransactionRepository transactionRepository;
	private final PriceRepository priceRepository;
	private final FxRateRepository fxRateRepository;
	private final ManualValuationRepository valuationRepository;
	private final PortfolioSnapshotRepository snapshotRepository;
	private final InvestorProfileRepository profileRepository;
	private final AlertRuleRepository alertRuleRepository;

	public Export portfolio() {
		ZonedDateTime at = ZonedDateTime.now(ZONE);
		LocalDate today = at.toLocalDate();
		Inputs inputs = dataLoader.load();
		Result now = PortfolioValuator.valueAt(inputs, today);
		List<PortfolioSnapshot> snapshots = snapshotRepository.findAllByOrderBySnapshotDateAsc();
		List<ManualValuation> valuations = valuationRepository.findAll().stream()
				.sorted(Comparator.comparing(ManualValuation::getValuationDate).thenComparing(ManualValuation::getId)).toList();
		List<FxRate> fxRates = fxRateRepository.findAll().stream()
				.sorted(Comparator.comparing(FxRate::getCurrency).thenComparing(FxRate::getRateDate)).toList();
		List<AlertRule> alerts = alertRuleRepository.findAll().stream().sorted(Comparator.comparing(AlertRule::getId)).toList();
		List<InvestorProfile> profiles = profileRepository.findAll();

		Section accounts = accounts(inputs.accounts());
		Section instruments = instruments(inputs);
		Section ledger = ledger(inputs);
		Section history = history(snapshots);
		Section insurance = insurance(valuations, inputs);
		Section rates = fxRates(fxRates);
		Section profile = profile(profiles);
		Section rules = alerts(alerts, inputs);
		Section balances = balances(inputs, now);

		List<List<String>> checks = new ArrayList<>();
		check(checks, "계좌 행 수", accountRepository.count(), accounts.rows().size());
		check(checks, "종목 행 수", instrumentRepository.count(), instruments.rows().size());
		check(checks, "거래 행 수", transactionRepository.count(), ledger.rows().size());
		check(checks, "일별 자산 기록 행 수", snapshotRepository.count(), history.rows().size());
		check(checks, "보험 평가 행 수", valuationRepository.count(), insurance.rows().size());
		check(checks, "환율 행 수", fxRateRepository.count(), rates.rows().size());
		check(checks, "투자 성향 행 수", profileRepository.count(), profile.rows().size());
		check(checks, "알림 행 수", alertRuleRepository.count(), rules.rows().size());
		check(checks, "수량이 원장 합계와 다른 보유 종목 수", 0, quantityMismatches(inputs, now, today));
		check(checks, "계좌별 자산 합계와 총자산", now.totalAssets(), total(balances, 3, 4, 5));
		check(checks, "계좌별 대출 합계와 총부채", now.totalLiabilities(), total(balances, 6));

		List<Section> sections = new ArrayList<>(List.of(codes(), accounts, instruments, ledger,
				holdings(inputs, now), profits(inputs, now), balances, totals(inputs, now, snapshots, today),
				history, insurance, rates, profile, rules, memos(inputs, valuations, alerts), checks(checks)));
		return new Export("내 투자 데이터", guide(at), sections);
	}

	public Export prices() {
		ZonedDateTime at = ZonedDateTime.now(ZONE);
		Map<Long, Instrument> instruments = new HashMap<>();
		instrumentRepository.findAll().forEach(instrument -> instruments.put(instrument.getId(), instrument));
		List<List<String>> rows = priceRepository.findAll().stream()
				.sorted(Comparator.comparing(Price::getInstrumentId).thenComparing(Price::getPriceDate))
				.map(price -> {
					Instrument instrument = instruments.get(price.getInstrumentId());
					return row(price.getInstrumentId(), code(instrument), instrument.getName(), price.getPriceDate(),
							price.getClosePrice(), instrument.getTradingCurrency(), price.getSource(), price.isFinalized(),
							price.getCapturedAt());
				}).toList();
		List<List<String>> checks = new ArrayList<>();
		check(checks, "시세 행 수", priceRepository.count(), rows.size());
		return new Export("내 투자 데이터 - 시세 이력", List.of(
				"기준 시각: " + TIME.format(at) + " KST",
				"등록한 모든 종목(보유, 과거 보유, 관심)의 저장된 일별 가격입니다. 종목ID는 '내 투자 데이터' 파일의 종목ID와 같습니다.",
				"가격은 통화 열의 통화 기준이며 주식 분할이나 배당에 맞춰 조정하지 않았습니다.",
				"종가확정이 '아니오'인 행은 장중 가격일 수 있습니다. 저장된 날짜만 있으며 빠진 날짜는 휴장일이거나 수집하지 않은 날입니다."),
				List.of(section("1. 일별 시세 [저장값]", List.of(),
						"종목ID,종목코드,종목명,날짜,가격,통화,출처,종가확정,수집시각", rows), checks(checks)));
	}

	private static List<String> guide(ZonedDateTime at) {
		return List.of(
				"기준 시각: " + TIME.format(at) + " KST. 모든 표는 이 시점의 데이터입니다.",
				"[저장값]은 기록된 숫자 그대로이고 [계산값]은 저장값으로 계산한 결과이며 화면용 반올림을 하지 않았습니다.",
				"금액 단위는 원(KRW)입니다. 체결가, 평단, 현재가만 통화 열의 통화 기준입니다. '없음'은 값이 없다는 뜻이며 0과 다릅니다.",
				"표는 계좌ID와 종목ID로 연결됩니다. 거래는 거래일, 거래ID 순서로 계산합니다.",
				"평단 = 매수한 수량 x 체결가의 합계 / 수량 (이동평균, 수수료 제외). 원가 = 정산금액 합계 (수수료와 매수 당시 환율 포함).",
				"매도하면 원가와 매수금액이 판 수량의 비율만큼 줄어듭니다. 실현손익 = 매도 정산금액 - 판 수량의 원가.",
				"평가액 = 수량 x 현재가 x 환율. 평가손익 = 평가액 - 원가. 수익률 = 평가손익 / 원가 x 100.",
				"XIRR은 입출금 시점을 반영한 수익률로, 기간이 1년 미만이면 연환산하지 않습니다. TWR은 일별 자산 기록 사이의 수익률을 이어 붙인 값입니다. 둘 다 투자 계좌(BROKERAGE, ISA, PENSION_SAVINGS, IRP)만 대상입니다.",
				"한계 1: 기초잔고(OPENING) 이전의 개별 매매는 기록에 없습니다. 기초잔고의 가격은 매입 평단 또는 등록일 가격입니다.",
				"한계 2: 외화 예수금은 따로 관리하지 않습니다. 해외 주식은 원화로 결제한 것으로 기록합니다.",
				"한계 3: 일별 자산 기록은 저장 당시의 값입니다. 나중에 입력한 과거 날짜의 거래는 그 전 기록에 반영되지 않습니다.",
				"한계 4: 시세일이 '없음'인 종목은 시세가 없어 평단으로, 환율이 없으면 매수 당시 평균 환율로 평가했습니다. 종가확정이 '아니오'면 장중 가격일 수 있습니다.",
				"넣지 않은 것: 기관명, 계좌번호, AI가 쓴 글, 기록을 입력한 시각. 일별 시세는 '시세 이력' 파일에 있습니다.",
				"표는 첫 줄이 열 제목이고 한 줄이 기록 하나입니다. 칸은 | 로 구분하며 쪽이 바뀌면 열 제목을 다시 적습니다. 값에 있던 | 는 / 로 바꿔 적었습니다.",
				"[U+1F4C8]처럼 적힌 부분은 글꼴에 없는 문자(이모지 등)의 유니코드 번호입니다.");
	}

	private static Section codes() {
		return section("1. 코드 뜻", List.of(), "구분,코드,뜻", List.of(
				row("거래유형", "OPENING", "기초잔고. 종목이 없으면 현금, 있으면 보유 수량. 현금은 늘고 종목은 현금 변화 없음"),
				row("거래유형", "DEPOSIT / WITHDRAW", "외부 입금 / 출금"),
				row("거래유형", "TRANSFER_IN / TRANSFER_OUT", "내 계좌 사이의 이체 입금 / 출금"),
				row("거래유형", "BUY / SELL", "매수 (현금 감소) / 매도 (현금 증가, 수수료와 세금을 뺀 정산금액)"),
				row("거래유형", "DIVIDEND / INTEREST", "분배금과 배당 / 이자. 정산금액은 세후 입금액"),
				row("거래유형", "FEE / TAX", "따로 청구된 수수료 / 세금"),
				row("거래유형", "LOAN_DRAW / LOAN_REPAY", "대출 실행 / 원금 상환"),
				row("계좌유형", "BROKERAGE / ISA / PENSION_SAVINGS / IRP", "일반 증권 / ISA / 연금저축 / 퇴직연금"),
				row("계좌유형", "BANK / CMA / TIME_DEPOSIT / INSTALLMENT_SAVINGS", "입출금 / CMA / 예금 / 적금"),
				row("계좌유형", "INSURANCE / LOAN", "보험 (해약환급금으로 평가) / 대출"),
				row("상환방식", "EQUAL_PAYMENT / EQUAL_PRINCIPAL / BULLET", "원리금균등 / 원금균등 / 만기일시"),
				row("ISA유형", "GENERAL / LOW_INCOME", "일반형 / 서민형"),
				row("기초자산", "EQUITY / BOND / COMMODITY / REIT / CASH_LIKE / MIXED", "주식 / 채권 / 원자재 / 부동산 / 현금성 / 혼합"),
				row("투자지역", "KR / US / GLOBAL / DM / EM / CN / JP / OTHER", "한국 / 미국 / 전세계 / 선진국 / 신흥국 / 중국 / 일본 / 기타"),
				row("세금유형", "DOMESTIC_EQUITY_ETF / OTHER_ETF / DOMESTIC_STOCK / FOREIGN_STOCK", "국내주식형 ETF / 기타 ETF / 국내 주식 / 해외 주식"),
				row("알림조건", "PRICE_ABOVE / PRICE_BELOW", "가격 이상 / 이하"),
				row("알림조건", "DAILY_CHANGE_PCT", "하루 등락률 (%)"),
				row("알림조건", "RETURN_RATE_ABOVE / RETURN_RATE_BELOW", "평단 대비 수익률 이상 / 이하 (%)"),
				row("투자기간", "SHORT / MEDIUM / LONG", "단기 / 중기 / 장기"),
				row("위험성향", "CONSERVATIVE / BALANCED / AGGRESSIVE", "안정형 / 균형형 / 공격형")));
	}

	private static Section accounts(List<Account> accounts) {
		return section("2. 계좌 [저장값]", List.of(),
				"계좌ID,계좌이름,계좌유형,연금리(%),월납입 또는 상환액(KRW),상환방식,ISA유형,개설일,만기일,해지일",
				accounts.stream().map(a -> row(a.getId(), a.getName(), a.getAccountType(), a.getInterestRate(),
						a.getMonthlyPayment(), a.getRepaymentType(), a.getIsaBenefitType(), a.getOpenedAt(),
						a.getMaturityDate(), a.getClosedAt())).toList());
	}

	private static Section instruments(Inputs inputs) {
		return section("3. 종목 [저장값]", List.of("보유하지 않은 관심 종목과 과거 보유 종목도 포함합니다."),
				"종목ID,종목코드,종목명,통화,종류,기초자산,투자지역,환헤지,세금유형,시세출처,사용중,관심종목",
				inputs.instruments().values().stream().sorted(Comparator.comparing(Instrument::getId))
						.map(i -> row(i.getId(), code(i), i.getName(), i.getTradingCurrency(), i.getInstrumentType(),
								i.getUnderlyingAssetClass(), i.getExposureRegion(), i.isFxHedged(), i.getTaxType(),
								i.getPriceSource(), i.isActive(), i.isWatched())).toList());
	}

	private static Section ledger(Inputs inputs) {
		Map<UUID, List<LedgerTransaction>> transfers = new HashMap<>();
		for (LedgerTransaction t : inputs.transactions()) {
			if (t.getTransferGroupId() != null) {
				transfers.computeIfAbsent(t.getTransferGroupId(), key -> new ArrayList<>()).add(t);
			}
		}
		Map<Long, Account> accounts = byId(inputs);
		return section("4. 거래 원장 전체 [저장값]", List.of("정산금액은 항상 양수이며 늘고 주는 방향은 거래유형이 정합니다.",
						"정산금액(USD)이 있으면 달러 현금이 움직인 거래이고, KRW 금액은 그 환율로 바꾼 값입니다. 비어 있으면 원화 현금이 움직였습니다.",
						"같은 계좌 안의 이체 입금·출금 한 쌍은 환전입니다."),
				"거래ID,거래일,거래유형,계좌ID,계좌이름,종목ID,종목코드,종목명,수량,체결가,통화,환율,정산금액(KRW),수수료(KRW),세금(KRW),이체 상대 거래ID,정산금액(USD)",
				inputs.transactions().stream().map(t -> {
					Instrument i = t.getInstrumentId() == null ? null : inputs.instruments().get(t.getInstrumentId());
					Long other = transfers.getOrDefault(t.getTransferGroupId(), List.of()).stream()
							.map(LedgerTransaction::getId).filter(id -> !id.equals(t.getId())).findFirst().orElse(null);
					return row(t.getId(), t.getTradeDate(), t.getType(), t.getAccountId(), accounts.get(t.getAccountId()).getName(),
							t.getInstrumentId(), code(i), i == null ? null : i.getName(), t.getQuantity(), t.getPrice(),
							i == null ? "KRW" : i.getTradingCurrency(), t.getFxRate(), t.getAmount(), t.getFee(), t.getTax(), other,
							t.getAmountUsd());
				}).toList());
	}

	private static Section holdings(Inputs inputs, Result now) {
		return section("5. 현재 보유 종목 [계산값]", List.of("같은 종목이라도 계좌마다 한 줄입니다. 가격손익과 환율손익은 외화 종목만 있으며 더하면 평가손익입니다."),
				"계좌ID,계좌이름,종목ID,종목코드,종목명,수량,평단,현재가,통화,시세일,종가확정,환율,원가(KRW),평가액(KRW),평가손익(KRW),수익률(%),가격손익(KRW),환율손익(KRW)",
				now.holdings().stream()
						.sorted(Comparator.comparing((HoldingValue h) -> h.valuation().marketValueKrw()).reversed())
						.map(h -> row(h.account().getId(), h.account().getName(), h.instrument().getId(), code(h.instrument()),
								h.instrument().getName(), h.position().quantity(), h.position().avgPriceLocal(), h.closePrice(),
								h.instrument().getTradingCurrency(), h.priceDate(),
								h.priceDate() == null ? null
										: inputs.pricesByInstrument().get(h.instrument().getId()).get(h.priceDate()).isFinalized(),
								h.fxRate(), h.position().costKrw(), h.valuation().marketValueKrw(), h.valuation().unrealizedKrw(),
								h.valuation().returnRatePercent(), h.valuation().priceEffectKrw(), h.valuation().fxEffectKrw()))
						.toList());
	}

	private static Section profits(Inputs inputs, Result now) {
		Map<Long, Account> accounts = byId(inputs);
		return section("6. 종목별 실현손익과 분배금 [계산값]", List.of("모두 판 종목도 포함합니다. 모두 판 종목의 남은 수량은 0입니다."),
				"계좌ID,계좌이름,종목ID,종목코드,종목명,남은 수량,실현손익(KRW),받은 분배금과 배당(KRW)",
				now.ledger().positions().values().stream().map(p -> {
					Instrument i = inputs.instruments().get(p.instrumentId());
					return row(p.accountId(), accounts.get(p.accountId()).getName(), p.instrumentId(), code(i), i.getName(),
							p.quantity(), p.realizedKrw(), p.dividendsKrw());
				}).toList());
	}

	private static Section balances(Inputs inputs, Result now) {
		Map<Long, BigDecimal> securities = new HashMap<>();
		now.holdings().forEach(h -> securities.merge(h.account().getId(), h.valuation().marketValueKrw(), BigDecimal::add));
		return section("7. 계좌별 잔액 [계산값]", List.of(),
				"계좌ID,계좌이름,계좌유형,현금 합계(KRW),종목 평가액(KRW),보험 평가액(KRW),대출 잔액(KRW),원화 현금(KRW),달러 현금(USD),적용 환율",
				inputs.accounts().stream().map(a -> {
					boolean loan = a.getAccountType() == AccountType.LOAN;
					boolean insured = a.getAccountType() == AccountType.INSURANCE;
					BigDecimal value = now.accountValues().get(a.getId());
					BigDecimal won = loan || insured ? BigDecimal.ZERO
							: now.ledger().cashByAccount().getOrDefault(a.getId(), BigDecimal.ZERO);
					BigDecimal dollars = now.ledger().usdByAccount().getOrDefault(a.getId(), BigDecimal.ZERO);
					return row(a.getId(), a.getName(), a.getAccountType(),
							won.add(dollars.multiply(now.usdRate())),
							securities.getOrDefault(a.getId(), BigDecimal.ZERO),
							insured ? value : BigDecimal.ZERO, loan ? value : BigDecimal.ZERO,
							won, dollars, dollars.signum() == 0 ? null : now.usdRate());
				}).toList());
	}

	private static Section totals(Inputs inputs, Result now, List<PortfolioSnapshot> snapshots, LocalDate today) {
		List<CashFlow> flows = PortfolioValuator.scopeFlows(inputs, null, today);
		BigDecimal contributed = flows.stream().map(CashFlow::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
		BigDecimal unrealized = now.holdings().stream().map(h -> h.valuation().unrealizedKrw())
				.reduce(BigDecimal.ZERO, BigDecimal::add);
		Xirr xirr = ReturnCalculator.xirr(flows, now.scopeValue(), today);
		return section("8. 전체 합계와 수익률 [계산값]", List.of(), "항목,값,단위", List.of(
				row("총자산", now.totalAssets(), "KRW"),
				row("총부채", now.totalLiabilities(), "KRW"),
				row("순자산", now.netWorth(), "KRW"),
				row("현금성 자산", now.cashEquivalent(), "KRW"),
				row("투자 자산 (연금 계좌 제외)", now.investment(), "KRW"),
				row("연금과 보험", now.pensionInsurance(), "KRW"),
				row("투자 계좌 평가액 (수익률 계산 대상)", now.scopeValue(), "KRW"),
				row("투자 계좌에 넣은 돈 (출금 차감)", contributed, "KRW"),
				row("평가손익", unrealized, "KRW"),
				row("실현손익", now.ledger().realizedProfit(), "KRW"),
				row("받은 분배금과 배당", now.ledger().dividendIncome(), "KRW"),
				row("XIRR", xirr == null ? null : xirr.ratePercent(), "%"),
				row("XIRR 연환산 여부", xirr == null ? null : xirr.annualized(), null),
				row("TWR", DashboardServiceImpl.twr(now, snapshots, today, contributed), "%"),
				row("TWR 시작일", snapshots.isEmpty() ? null : snapshots.get(0).getSnapshotDate(), null)));
	}

	private static Section history(List<PortfolioSnapshot> snapshots) {
		return section("9. 일별 자산 기록 [저장값]", List.of("금액은 모두 KRW입니다."),
				"날짜,현금성,투자,연금과 보험,총자산,총부채,순자산,투자 계좌 평가액,직전 기록 이후 순입금,누적 투자금,사용한 시세 중 가장 오래된 날짜,저장시각",
				snapshots.stream().map(s -> row(s.getSnapshotDate(), s.getCashEquivalent(), s.getInvestment(),
						s.getPensionInsurance(), s.getTotalAssets(), s.getTotalLiabilities(), s.getNetWorth(), s.getScopeValue(),
						s.getScopeNetFlow(), s.getScopeCumulativeFlow(), s.getPriceAsOf(), s.getComputedAt())).toList());
	}

	private static Section insurance(List<ManualValuation> valuations, Inputs inputs) {
		Map<Long, Account> accounts = byId(inputs);
		return section("10. 보험 평가 이력 [저장값]", List.of(), "평가ID,계좌ID,계좌이름,평가일,평가액(KRW)",
				valuations.stream().map(v -> row(v.getId(), v.getAccountId(), accounts.get(v.getAccountId()).getName(),
						v.getValuationDate(), v.getAmount())).toList());
	}

	private static Section fxRates(List<FxRate> rates) {
		return section("11. 환율 이력 [저장값]", List.of(), "통화,날짜,1단위당 원화(KRW),출처,수집시각",
				rates.stream().map(r -> row(r.getCurrency(), r.getRateDate(), r.getRateToKrw(), r.getSource(), r.getCapturedAt()))
						.toList());
	}

	private static Section profile(List<InvestorProfile> profiles) {
		return new Section("12. 투자 성향과 목표 [저장값]", List.of(), List.of("월 투자금(KRW)", "투자기간", "위험성향", "수정시각", "목표"),
				profiles.stream().map(p -> row(p.getMonthlyContributionKrw(), p.getHorizon(), p.getRiskTolerance(),
						p.getUpdatedAt(), p.getInvestmentGoal())).toList());
	}

	private static Section alerts(List<AlertRule> rules, Inputs inputs) {
		return section("13. 가격 알림 조건 [저장값]", List.of("종목이 '없음'이면 전체 종목에 적용합니다."),
				"알림ID,종목ID,종목코드,알림조건,기준값,켜짐,한 번만,재알림 대기(분),마지막 알림시각",
				rules.stream().map(r -> row(r.getId(), r.getInstrumentId(), code(inputs.instruments().get(r.getInstrumentId())),
						r.getRuleType(), r.getThresholdValue(), r.isEnabled(), r.isOneShot(), r.getCooldownMinutes(),
						r.getLastTriggeredAt())).toList());
	}

	private static Section memos(Inputs inputs, List<ManualValuation> valuations, List<AlertRule> alerts) {
		List<List<String>> rows = new ArrayList<>();
		addMemos(rows, "계좌", inputs.accounts(), Account::getId, Account::getMemo);
		addMemos(rows, "종목", inputs.instruments().values().stream().sorted(Comparator.comparing(Instrument::getId)).toList(),
				Instrument::getId, Instrument::getWatchMemo);
		addMemos(rows, "거래", inputs.transactions(), LedgerTransaction::getId, LedgerTransaction::getMemo);
		addMemos(rows, "보험 평가", valuations, ManualValuation::getId, ManualValuation::getMemo);
		addMemos(rows, "알림", alerts, AlertRule::getId, AlertRule::getMemo);
		return new Section("14. 메모 [저장값]", List.of("각 표의 ID에 적어 둔 메모입니다. 메모가 없는 기록은 나오지 않습니다."),
				List.of("대상", "ID", "메모"), rows);
	}

	private static <T> void addMemos(
			List<List<String>> rows, String target, List<T> items, Function<T, Long> id, Function<T, String> memo) {
		for (T item : items) {
			if (StringUtils.hasText(memo.apply(item))) {
				rows.add(row(target, id.apply(item), memo.apply(item)));
			}
		}
	}

	/** Refuses the export when something does not add up: a wrong file is worse than none. */
	private static Section checks(List<List<String>> checks) {
		return section("검산 결과", List.of("저장소의 값과 이 파일에 쓴 값을 비교했습니다. 하나라도 다르면 파일을 만들지 않습니다."),
				"항목,기준값,이 파일의 값,결과", checks);
	}

	private static void check(List<List<String>> checks, String name, long expected, long actual) {
		check(checks, name, BigDecimal.valueOf(expected), BigDecimal.valueOf(actual));
	}

	static void check(List<List<String>> checks, String name, BigDecimal expected, BigDecimal actual) {
		if (expected.compareTo(actual) != 0) {
			throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
					"검산이 맞지 않아 파일을 만들지 않았습니다 (%s: 기준 %s, 결과 %s)".formatted(name, text(expected), text(actual)));
		}
		checks.add(row(name, expected, actual, "일치"));
	}

	/** Plain sum of the ledger's quantities, without the moving-average replay the holdings come from. */
	private static long quantityMismatches(Inputs inputs, Result now, LocalDate today) {
		Map<PositionKey, BigDecimal> sums = new HashMap<>();
		for (LedgerTransaction t : inputs.transactions()) {
			if (t.getInstrumentId() == null || t.getQuantity() == null || t.getTradeDate().isAfter(today)) {
				continue;
			}
			BigDecimal signed = switch (t.getType()) {
				case OPENING, BUY -> t.getQuantity();
				case SELL -> t.getQuantity().negate();
				default -> BigDecimal.ZERO;
			};
			sums.merge(new PositionKey(t.getAccountId(), t.getInstrumentId()), signed, BigDecimal::add);
		}
		return now.ledger().positions().entrySet().stream()
				.filter(entry -> entry.getValue().quantity()
						.compareTo(sums.getOrDefault(entry.getKey(), BigDecimal.ZERO)) != 0)
				.count();
	}

	/** Adds up the figures exactly as they were written to the table. */
	private static BigDecimal total(Section section, int... columns) {
		BigDecimal total = BigDecimal.ZERO;
		for (List<String> row : section.rows()) {
			for (int column : columns) {
				total = total.add(new BigDecimal(row.get(column)));
			}
		}
		return total;
	}

	private static Map<Long, Account> byId(Inputs inputs) {
		Map<Long, Account> accounts = new HashMap<>();
		inputs.accounts().forEach(account -> accounts.put(account.getId(), account));
		return accounts;
	}

	private static String code(Instrument instrument) {
		return instrument == null ? null : TransactionCsv.instrumentCode(instrument);
	}

	private static Section section(String title, List<String> notes, String columns, List<List<String>> rows) {
		return new Section(title, notes, List.of(columns.split(",")), rows);
	}

	private static List<String> row(Object... values) {
		List<String> row = new ArrayList<>(values.length);
		for (Object value : values) {
			row.add(text(value));
		}
		return row;
	}

	private static String text(Object value) {
		if (value == null) {
			return NONE;
		}
		if (value instanceof BigDecimal number) {
			return PortfolioNumbers.plain(number).toPlainString();
		}
		if (value instanceof Boolean flag) {
			return flag ? "예" : "아니오";
		}
		if (value instanceof LocalDateTime time) {
			return TIME.format(time);
		}
		if (value instanceof Instant instant) {
			return TIME.format(instant.atZone(ZONE));
		}
		return Objects.toString(value);
	}
}
