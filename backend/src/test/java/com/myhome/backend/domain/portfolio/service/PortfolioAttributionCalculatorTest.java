package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.myhome.backend.domain.portfolio.dto.DashboardDtos.DayChange;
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
import java.time.ZonedDateTime;
import java.util.ArrayList;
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
		assertThat(attr.investmentGain()).as("neither the deposit nor the buy is a gain").isEqualByComparingTo("165000");
		assertThat(attr.boughtAmount()).isEqualByComparingTo("500000");
		assertThat(attr.soldAmount()).isEqualByComparingTo("0");
		// Identity check: netWorthChange == netContribution + marketGain + incomeGain
		assertThat(attr.netContribution().add(attr.marketGain()).add(attr.incomeGain()))
				.isEqualByComparingTo(attr.netWorthChange());

		// Holding contribution excludes the 500,000 buy cost -> +150,000 price + 15,000 div = +165,000!
		assertThat(attr.holdings().get(0).contributionKrw()).isEqualByComparingTo("165000");
	}

	@Test
	void supportsHistoricalMonthNavigationAndStopsAtTrackingStart() {
		Account isa = account(1L, "IBK ISA", AccountType.ISA);
		Instrument sp500 = instrument(10L, "360750", "TIGER 미국S&P500", AssetClass.EQUITY, Region.US);

		LocalDate trackStart = LocalDate.of(2026, 10, 15);
		LocalDate octEnd = LocalDate.of(2026, 10, 31);
		LocalDate novEnd = LocalDate.of(2026, 11, 30);
		LocalDate today = LocalDate.of(2026, 12, 17);

		Inputs inputs = new Inputs(
				List.of(isa),
				Map.of(10L, sp500),
				List.of(tx(1L, 1L, TransactionType.OPENING, trackStart, 10L, "100", "20000", "2000000")),
				Map.of(10L, priceSeries(10L, Map.of(
						trackStart, "20000",
						octEnd, "21000",
						novEnd, "22000",
						today, "23000"))),
				Map.of(),
				Map.of());

		PortfolioValuator.Result todayResult = PortfolioValuator.valueAt(inputs, today);

		// Current month (Dec 2026): base = 11/30, end = 12/17 -> +100,000, prevAsOf = 11/30, nextAsOf = null
		var dec = PortfolioAttributionCalculator.compute(inputs, todayResult, today, AttributionPeriod.M1, null).attribution();
		assertThat(dec.currentPeriod()).isTrue();
		assertThat(dec.baseDate()).isEqualTo(novEnd);
		assertThat(dec.asOfDate()).isEqualTo(today);
		assertThat(dec.netWorthChange()).isEqualByComparingTo("100000");
		assertThat(dec.prevAsOf()).isEqualTo(novEnd);
		assertThat(dec.nextAsOf()).isNull();

		// Previous month (Nov 2026): asOf = 11/30 -> base = 10/31, end = 11/30 -> +100,000, prev = 10/31, next = 12/17
		var nov = PortfolioAttributionCalculator.compute(inputs, todayResult, today, AttributionPeriod.M1, novEnd).attribution();
		assertThat(nov.currentPeriod()).isFalse();
		assertThat(nov.periodLabel()).isEqualTo("2026년 11월");
		assertThat(nov.baseDate()).isEqualTo(octEnd);
		assertThat(nov.asOfDate()).isEqualTo(novEnd);
		assertThat(nov.netWorthChange()).isEqualByComparingTo("100000");
		assertThat(nov.prevAsOf()).isEqualTo(octEnd);
		assertThat(nov.nextAsOf()).isEqualTo(today);

		// Oct 2026: base clamped to trackingStartDate (10/15), prevAsOf becomes null
		var oct = PortfolioAttributionCalculator.compute(inputs, todayResult, today, AttributionPeriod.M1, octEnd).attribution();
		assertThat(oct.clampedToTrackingStart()).isTrue();
		assertThat(oct.baseDate()).isEqualTo(trackStart);
		assertThat(oct.asOfDate()).isEqualTo(octEnd);
		assertThat(oct.netWorthChange()).isEqualByComparingTo("100000");
		assertThat(oct.prevAsOf()).isNull();
		assertThat(oct.nextAsOf()).isEqualTo(novEnd);
	}

	@Test
	void keepsLastNightsUsSessionApartOnceTheKoreanDayHasStarted() {
		LocalDate wed = LocalDate.of(2026, 12, 16);
		LocalDate thu = LocalDate.of(2026, 12, 17);
		LocalDate fri = LocalDate.of(2026, 12, 18);
		Map<LocalDate, String> kr = Map.of(wed, "1000", thu, "1010", fri, "1030");
		Map<LocalDate, String> us = Map.of(wed, "100", thu, "110");

		// Friday 14:00: Thursday's US session (+10 x 10 x 1,400) is last night, today holds only the rate move.
		DayChange usDay = day("2026-12-18T14:00", 20L, kr, us, List.of());
		assertThat(usDay.label()).isEqualTo("어젯밤");
		assertThat(usDay.lastSessionKrw()).isEqualByComparingTo("140000");
		assertThat(usDay.lastSessionRate()).isEqualByComparingTo("10");
		assertThat(usDay.sinceLabel()).isEqualTo("오늘 환율");
		assertThat(day("2026-12-18T14:00", 10L, kr, us, List.of())).isEqualTo(new DayChange("오늘", null, null, null));

		// Before the Korean open the session is still part of the 1D change, so it only gets its name.
		Map<LocalDate, String> krThu = Map.of(wed, "1000", thu, "1010");
		assertThat(day("2026-12-18T07:00", 20L, krThu, us, List.of())).isEqualTo(new DayChange("어젯밤", null, null, null));
		assertThat(day("2026-12-18T07:00", 10L, krThu, us, List.of())).isEqualTo(new DayChange("어제", null, null, null));
		assertThat(day("2026-12-18T02:00", 20L, krThu, us, List.of()).label()).isEqualTo("오늘");

		// A US holiday on Thursday: Friday still shows Wednesday's session, by date.
		LocalDate tue = wed.minusDays(1);
		DayChange holiday = day("2026-12-18T14:00", 20L,
				Map.of(tue, "990", wed, "1000", thu, "1010", fri, "1030"), Map.of(tue, "90", wed, "100"), List.of());
		assertThat(holiday.label()).isEqualTo("12/16 장");
		assertThat(holiday.lastSessionKrw()).isEqualByComparingTo("140000");

		// Bought more today: what is left over is not only the exchange rate.
		DayChange added = day("2026-12-18T14:00", 20L, kr, us,
				List.of(tx(3L, 1L, TransactionType.BUY, fri, 20L, "1", "110", "154000")));
		assertThat(added.lastSessionKrw()).isEqualByComparingTo("140000");
		assertThat(added.sinceLabel()).isEqualTo("오늘");
	}

	@Test
	void countsFromTheLastMarketDayWhenTheMarketsHaveBeenClosedForDays() {
		LocalDate nov = LocalDate.of(2026, 11, 30);
		LocalDate dec29 = LocalDate.of(2026, 12, 29);
		LocalDate dec30 = LocalDate.of(2026, 12, 30);
		LocalDate dec31 = LocalDate.of(2026, 12, 31);
		LocalDate saturday = LocalDate.of(2027, 1, 2);
		// KRX last traded on 12/30, the US on 12/31; both were closed on New Year's Day.
		Inputs inputs = koreaAndUs(List.of(),
				Map.of(nov, "950", dec29, "1000", dec30, "1020"), Map.of(nov, "90", dec30, "100", dec31, "105"));
		Result result = PortfolioValuator.valueAt(inputs, saturday);

		PeriodAttribution day = PortfolioAttributionCalculator.compute(inputs, result, saturday, AttributionPeriod.D1).attribution();
		assertThat(day.periodLabel()).startsWith("12/31");
		HoldingContribution kr = day.holdings().stream().filter(h -> h.instrumentId() == 10L).findFirst().orElseThrow();
		HoldingContribution us = day.holdings().stream().filter(h -> h.instrumentId() == 20L).findFirst().orElseThrow();
		assertThat(kr.contributionKrw()).as("not in the total").isEqualByComparingTo("0");
		assertThat(kr.lastSessionKrw()).isEqualByComparingTo("20");
		assertThat(kr.lastSessionRate()).isEqualByComparingTo("2");
		assertThat(us.returnRate()).isPositive();
		assertThat(us.lastSessionKrw()).as("already in the total").isNull();

		PeriodAttribution month = PortfolioAttributionCalculator.compute(inputs, result, saturday, AttributionPeriod.M1).attribution();
		assertThat(month.baseDate()).isEqualTo(nov);
		assertThat(month.asOfDate()).isEqualTo(dec31);
		assertThat(month.currentPeriod()).isTrue();
		assertThat(month.nextAsOf()).isNull();
		assertThat(month.periodLabel()).isEqualTo("2026년 12월");
		assertThat(month.sessionNotice()).isEqualTo("1월 첫 장은 1/4(월)");
		assertThat(month.holdings()).allSatisfy(h -> assertThat(h.returnRate()).isPositive());
		PeriodAttribution year = PortfolioAttributionCalculator.compute(inputs, result, saturday, AttributionPeriod.Y1).attribution();
		assertThat(year.asOfDate()).isEqualTo(dec31);
		assertThat(year.sessionNotice()).isEqualTo("2027년 첫 장은 1/4(월)");
		assertThat(year.investmentGain()).isPositive();

		// The first market day of January ends it.
		LocalDate monday = LocalDate.of(2027, 1, 4);
		Inputs opened = koreaAndUs(List.of(),
				Map.of(nov, "950", dec29, "1000", dec30, "1020", monday, "1030"), Map.of(nov, "90", dec30, "100", dec31, "105"));
		PeriodAttribution january = PortfolioAttributionCalculator.compute(
				opened, PortfolioValuator.valueAt(opened, monday), monday, AttributionPeriod.M1).attribution();
		assertThat(january.baseDate()).isEqualTo(dec31);
		assertThat(january.asOfDate()).isEqualTo(monday);
		assertThat(january.sessionNotice()).isNull();

		// A week without any market day still compares with the week before the last one.
		LocalDate afterLongHoliday = LocalDate.of(2027, 1, 7);
		PeriodAttribution week = PortfolioAttributionCalculator.compute(
				inputs, PortfolioValuator.valueAt(inputs, afterLongHoliday), afterLongHoliday, AttributionPeriod.W1).attribution();
		assertThat(week.baseDate()).isEqualTo(LocalDate.of(2026, 12, 24));
		assertThat(week.investmentGain()).isPositive();
	}

	private static DayChange day(String at, Long instrumentId, Map<LocalDate, String> kr, Map<LocalDate, String> us,
			List<LedgerTransaction> extra) {
		ZonedDateTime now = ZonedDateTime.parse(at + "+09:00[Asia/Seoul]");
		LocalDate today = now.toLocalDate();
		Inputs inputs = koreaAndUs(extra, kr, us);
		Result result = PortfolioValuator.valueAt(inputs, today);
		LocalDate base = PortfolioAttributionCalculator.compute(inputs, result, today, AttributionPeriod.D1).attribution().baseDate();
		return PortfolioAttributionCalculator.dayChanges(inputs, result, base, now)
				.get(new AccountInstrumentKey(1L, instrumentId));
	}

	/** One Korean and ten US shares held since November; the dollar moves only on 2026-12-18. */
	private static Inputs koreaAndUs(List<LedgerTransaction> extra, Map<LocalDate, String> kr, Map<LocalDate, String> us) {
		LocalDate start = LocalDate.of(2026, 11, 2);
		Instrument nvda = Instrument.builder()
				.symbol("NVDA").name("엔비디아").market(Market.NASDAQ).instrumentType(InstrumentType.STOCK)
				.tradingCurrency("USD").underlyingAssetClass(AssetClass.EQUITY).exposureRegion(Region.US)
				.fxHedged(false).taxType(TaxType.FOREIGN_STOCK).active(true).build();
		ReflectionTestUtils.setField(nvda, "id", 20L);
		List<LedgerTransaction> txs = new ArrayList<>(List.of(
				tx(1L, 1L, TransactionType.OPENING, start, 10L, "1", "1000", "1000"),
				tx(2L, 1L, TransactionType.OPENING, start, 20L, "10", "100", "1400000")));
		txs.addAll(extra);
		return new Inputs(List.of(account(1L, "토스", AccountType.BROKERAGE)),
				Map.of(10L, instrument(10L, "005380", "현대차", AssetClass.EQUITY, Region.KR), 20L, nvda), txs,
				Map.of(10L, priceSeries(10L, kr), 20L, priceSeries(20L, us)),
				Map.of("USD", new TreeMap<>(Map.of(start, new BigDecimal("1400"), LocalDate.of(2026, 12, 18), new BigDecimal("1390")))),
				Map.of());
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
