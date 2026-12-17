package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.myhome.backend.domain.portfolio.dto.DashboardDtos.HoldingContribution;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.PeriodAttribution;
import com.myhome.backend.domain.portfolio.entity.Account;
import com.myhome.backend.domain.portfolio.entity.Account.AccountType;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.Instrument.AssetClass;
import com.myhome.backend.domain.portfolio.entity.Instrument.InstrumentType;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.entity.Instrument.Region;
import com.myhome.backend.domain.portfolio.entity.Instrument.TaxType;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction.TransactionType;
import com.myhome.backend.domain.portfolio.entity.MarketDataSource;
import com.myhome.backend.domain.portfolio.entity.Price;
import com.myhome.backend.domain.portfolio.service.PortfolioAttributionCalculator.AccountInstrumentKey;
import com.myhome.backend.domain.portfolio.service.PortfolioAttributionCalculator.AttributionComputation;
import com.myhome.backend.domain.portfolio.service.PortfolioAttributionCalculator.AttributionPeriod;
import com.myhome.backend.domain.portfolio.service.PortfolioValuator.Inputs;
import com.myhome.backend.domain.portfolio.service.PortfolioValuator.Result;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class PortfolioAttributionCalculatorTest {

	@Test
	void clampsToTrackingStartDateSoHistoricalOpeningLossNeverPollutesMonthlyOrWeeklyReturn() {
		Account isa = account(1L, "IBK ISA", AccountType.ISA);
		Account dc = account(2L, "미래에셋 DC", AccountType.IRP);
		Instrument hyundai = instrument(10L, "005380", "현대차", AssetClass.EQUITY, Region.KR);
		Instrument sp500 = instrument(20L, "360750", "TIGER 미국S&P500", AssetClass.EQUITY, Region.US);

		LocalDate start = LocalDate.of(2026, 12, 16);
		LocalDate today = LocalDate.of(2026, 12, 17);

		// Historical avg buy price (563,800) entered on 12/16 while 12/16 market close is 264,500 (-53% historical loss)
		List<LedgerTransaction> txs = List.of(
				tx(1L, isa.getId(), TransactionType.OPENING, start, hyundai.getId(), "5", "563800", "2819000"),
				tx(2L, isa.getId(), TransactionType.OPENING, start, sp500.getId(), "553", "25567", "14138551"),
				tx(3L, dc.getId(), TransactionType.OPENING, start, sp500.getId(), "50", "25025", "1251250"));

		// 12/16 -> 12/17: Hyundai -4,500/sh (-22,500 total), S&P500 +200/sh (+120,600 across 603 shares)
		Map<Long, NavigableMap<LocalDate, Price>> prices = Map.of(
				hyundai.getId(), priceSeries(hyundai.getId(), Map.of(start, "264500", today, "260000")),
				sp500.getId(), priceSeries(sp500.getId(), Map.of(start, "23215", today, "23415")));

		Inputs inputs = new Inputs(List.of(isa, dc), Map.of(10L, hyundai, 20L, sp500), txs, prices, Map.of(), Map.of());
		Result todayResult = PortfolioValuator.valueAt(inputs, today);

		// 1M requested base (11/30) < trackingStartDate (12/16) -> clamped to 12/16 close!
		AttributionComputation monthly = PortfolioAttributionCalculator.compute(inputs, todayResult, today, AttributionPeriod.M1);
		PeriodAttribution attr = monthly.attribution();

		assertThat(attr.clampedToTrackingStart()).isTrue();
		assertThat(attr.baseDate()).isEqualTo(start);
		assertThat(attr.trackingStartDate()).isEqualTo(start);
		// ZERO fake deposit from OPENING, ZERO fake -2.9M historical loss! Pure 12/16 -> 12/17 move = +98,100 KRW!
		assertThat(attr.netContribution()).isEqualByComparingTo("0");
		assertThat(attr.incomeGain()).isEqualByComparingTo("0");
		assertThat(attr.marketGain()).isEqualByComparingTo("98100");
		assertThat(attr.netWorthChange()).isEqualByComparingTo("98100");

		// S&P500 combined across ISA (553) + DC (50) = 603 shares, +120,600 KRW (#1 winner)
		assertThat(attr.holdings()).hasSize(2);
		HoldingContribution first = attr.holdings().get(0);
		assertThat(first.symbol()).isEqualTo("360750");
		assertThat(first.quantity()).isEqualByComparingTo("603");
		assertThat(first.accountCount()).isEqualTo(2);
		assertThat(first.contributionKrw()).isEqualByComparingTo("120600");

		HoldingContribution second = attr.holdings().get(1);
		assertThat(second.symbol()).isEqualTo("005380");
		assertThat(second.contributionKrw()).isEqualByComparingTo("-22500");

		// Per-position deltas match exact shares (ISA S&P500 = +110,600, DC S&P500 = +10,000)
		assertThat(monthly.holdingDeltas().get(new AccountInstrumentKey(isa.getId(), sp500.getId())).changeKrw())
				.isEqualByComparingTo("110600");
		assertThat(monthly.holdingDeltas().get(new AccountInstrumentKey(dc.getId(), sp500.getId())).changeKrw())
				.isEqualByComparingTo("10000");

		// Account contributions match exact breakdown (ISA: +110,600 - 22,500 = +88,100; DC: +10,000)
		assertThat(attr.accounts()).hasSize(2);
		assertThat(attr.accounts().get(0).accountName()).isEqualTo("IBK ISA");
		assertThat(attr.accounts().get(0).investmentGainKrw()).isEqualByComparingTo("88100");
		assertThat(attr.accounts().get(1).accountName()).isEqualTo("미래에셋 DC");
		assertThat(attr.accounts().get(1).investmentGainKrw()).isEqualByComparingTo("10000");
	}

	@Test
	void separatesMidPeriodDepositBuyAndDividendIntoThreeExactComponents() {
		Account isa = account(1L, "IBK ISA", AccountType.ISA);
		Instrument sp500 = instrument(20L, "360750", "TIGER 미국S&P500", AssetClass.EQUITY, Region.US);

		LocalDate day0 = LocalDate.of(2026, 12, 1);
		LocalDate day5 = LocalDate.of(2026, 12, 6);
		LocalDate today = LocalDate.of(2026, 12, 10);

		List<LedgerTransaction> txs = List.of(
				tx(1L, isa.getId(), TransactionType.OPENING, day0, sp500.getId(), "100", "10000", "1000000"),
				// Mid-period deposit 500,000 + buy 50 shares @ 10,000 + dividend 15,000
				tx(2L, isa.getId(), TransactionType.DEPOSIT, day5, null, null, null, "500000"),
				tx(3L, isa.getId(), TransactionType.BUY, day5, sp500.getId(), "50", "10000", "500000"),
				tx(4L, isa.getId(), TransactionType.DIVIDEND, day5, sp500.getId(), null, null, "15000"));

		// Price rises 10,000 -> 11,000 (+1,000/sh on 150 shares = +150,000 price gain)
		Map<Long, NavigableMap<LocalDate, Price>> prices = Map.of(
				sp500.getId(), priceSeries(sp500.getId(), Map.of(day0, "10000", day5, "10000", today, "11000")));

		Inputs inputs = new Inputs(List.of(isa), Map.of(20L, sp500), txs, prices, Map.of(), Map.of());
		Result todayResult = PortfolioValuator.valueAt(inputs, today);

		// 1W (12/03) >= 12/01 -> NOT clamped!
		PeriodAttribution attr = PortfolioAttributionCalculator.compute(inputs, todayResult, today, AttributionPeriod.W1)
				.attribution();

		assertThat(attr.clampedToTrackingStart()).isFalse();
		// Base = 1,000,000; End = 150 * 11,000 + 15,000 cash = 1,665,000 -> change = +665,000
		assertThat(attr.netWorthChange()).isEqualByComparingTo("665000");
		assertThat(attr.netContribution()).isEqualByComparingTo("500000");
		assertThat(attr.incomeGain()).isEqualByComparingTo("15000");
		assertThat(attr.marketGain()).isEqualByComparingTo("150000");
		// Identity check: netWorthChange == netContribution + marketGain + incomeGain
		assertThat(attr.netContribution().add(attr.marketGain()).add(attr.incomeGain()))
				.isEqualByComparingTo(attr.netWorthChange());

		// Holding contribution excludes the 500,000 buy cost -> +150,000 price + 15,000 div = +165,000!
		assertThat(attr.holdings().get(0).contributionKrw()).isEqualByComparingTo("165000");
	}

	private static Account account(Long id, String name, AccountType type) {
		Account acc = Account.builder().name(name).institution("테스트증권").accountType(type).displayOrder(0).build();
		ReflectionTestUtils.setField(acc, "id", id);
		return acc;
	}

	private static Instrument instrument(Long id, String symbol, String name, AssetClass assetClass, Region region) {
		Instrument inst = Instrument.builder()
				.symbol(symbol).name(name).market(Market.KRX).instrumentType(InstrumentType.ETF)
				.tradingCurrency("KRW").underlyingAssetClass(assetClass).exposureRegion(region)
				.fxHedged(false).taxType(TaxType.OTHER_ETF).active(true).build();
		ReflectionTestUtils.setField(inst, "id", id);
		return inst;
	}

	private static LedgerTransaction tx(
			Long id, Long accountId, TransactionType type, LocalDate date, Long instrumentId,
			String qty, String price, String amount) {
		LedgerTransaction t = LedgerTransaction.builder()
				.accountId(accountId)
				.type(type)
				.tradeDate(date)
				.instrumentId(instrumentId)
				.quantity(qty == null ? null : new BigDecimal(qty))
				.price(price == null ? null : new BigDecimal(price))
				.fxRate(BigDecimal.ONE)
				.amount(new BigDecimal(amount))
				.fee(BigDecimal.ZERO)
				.tax(BigDecimal.ZERO)
				.build();
		ReflectionTestUtils.setField(t, "id", id);
		return t;
	}

	private static NavigableMap<LocalDate, Price> priceSeries(Long instrumentId, Map<LocalDate, String> values) {
		NavigableMap<LocalDate, Price> map = new TreeMap<>();
		values.forEach((d, v) -> {
			Price p = new Price(instrumentId, d);
			p.record(new BigDecimal(v), MarketDataSource.KIS, true, LocalDateTime.now());
			map.put(d, p);
		});
		return map;
	}
}
