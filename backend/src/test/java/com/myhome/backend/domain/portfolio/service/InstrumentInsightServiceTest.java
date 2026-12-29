package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.myhome.backend.domain.portfolio.client.KisClient;
import com.myhome.backend.domain.portfolio.client.KisClient.KisDailyPrice;
import com.myhome.backend.domain.portfolio.client.KisClient.KisValuation;
import com.myhome.backend.domain.portfolio.client.TossInvestClient;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.InstrumentInsightResponse;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.MarketComparison;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.Valuation;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.Instrument.AssetClass;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.entity.Instrument.Region;
import com.myhome.backend.domain.portfolio.entity.MarketDataSource;
import com.myhome.backend.domain.portfolio.entity.Price;
import com.myhome.backend.domain.portfolio.repository.InstrumentRepository;
import com.myhome.backend.domain.portfolio.repository.LedgerTransactionRepository;
import com.myhome.backend.domain.portfolio.repository.PriceRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class InstrumentInsightServiceTest {

	private static final LocalDate LAST_DAY = LocalDate.of(2026, 12, 24);

	private final InstrumentRepository instruments = mock(InstrumentRepository.class);
	private final PriceRepository prices = mock(PriceRepository.class);
	private final KisClient kis = mock(KisClient.class);
	private final InstrumentInsightService service = new InstrumentInsightServiceImpl(instruments, prices,
			mock(LedgerTransactionRepository.class), mock(TossInvestClient.class), kis,
			Clock.fixed(Instant.parse("2026-12-24T12:00:00Z"), ZoneOffset.UTC));

	@BeforeEach
	void sixtyDaysEndingTenPercentHigher() {
		when(kis.isConfigured()).thenReturn(true);
		List<Price> stored = IntStream.range(0, 60).mapToObj(day -> {
			Price price = new Price(1L, LAST_DAY.minusDays(day));
			price.record(new BigDecimal(day == 0 ? "110" : "100"), MarketDataSource.KIS, true, LocalDateTime.of(2026, 12, 24, 0, 0));
			return price;
		}).toList();
		when(prices.findTop60ByInstrumentIdOrderByPriceDateDesc(1L)).thenReturn(stored);
	}

	@Test
	void placesThePriceInItsYearAndComparesTheSameDaysWithTheMarket() {
		instrument(AssetClass.EQUITY, Region.KR);
		when(kis.fetchValuation(Market.KRX, "000001")).thenReturn(
				new KisValuation(new BigDecimal("12.30"), null, new BigDecimal("120"), new BigDecimal("80")));
		// The market is already a day ahead; that day must not count.
		benchmark("069500", LAST_DAY.plusDays(1));

		InstrumentInsightResponse insight = service.getInsight(1L);
		service.getInsight(1L);

		assertThat(insight.valuation()).isEqualTo(new Valuation(new BigDecimal("12.30"), null,
				new BigDecimal("120"), new BigDecimal("80"), new BigDecimal("75.00")));
		assertThat(insight.marketComparison()).isEqualTo(
				new MarketComparison("코스피200", new BigDecimal("7.00"), new BigDecimal("7.00")));
		verify(kis, times(1)).fetchValuation(any(), any());
		verify(kis, times(1)).fetchDomesticDailyPrices(eq("069500"), any(), any());
		verify(kis, times(2)).fetchDomesticDailyPrices(eq("000001"), any(), any());
	}

	@Test
	void asksTheBrokerAgainForAFreshReading() {
		instrument(AssetClass.EQUITY, Region.KR);
		benchmark("069500", LAST_DAY);
		when(kis.fetchValuation(any(), any())).thenReturn(new KisValuation(new BigDecimal("12.30"), null, null, null))
				.thenReturn(new KisValuation(new BigDecimal("12.90"), null, null, null));
		LocalDate recent = LAST_DAY.minusDays(10);
		when(kis.fetchDomesticDailyPrices("000001", recent, LAST_DAY)).thenReturn(List.of(new KisDailyPrice(LAST_DAY, new BigDecimal("111"))))
				.thenReturn(List.of(new KisDailyPrice(LAST_DAY, new BigDecimal("125"))));

		assertThat(service.getInsight(1L).metrics().latestClose()).isEqualByComparingTo("111");
		assertThat(service.getInsight(1L).metrics().latestClose()).as("kept for a while").isEqualByComparingTo("111");
		InstrumentInsightResponse fresh = service.getFreshInsight(1L);
		assertThat(fresh.metrics().latestClose()).isEqualByComparingTo("125");
		assertThat(fresh.valuation().per()).isEqualByComparingTo("12.90");
	}

	@Test
	void leavesTheComparisonOutWhenItWouldNotBeFair() {
		instrument(AssetClass.EQUITY, Region.US);
		benchmark("360750", LAST_DAY.minusDays(1));
		assertThat(service.getInsight(1L).marketComparison()).as("market prices are a day behind").isNull();

		instrument(AssetClass.BOND, Region.KR);
		assertThat(service.getInsight(1L).marketComparison()).as("bond fund").isNull();
	}

	@Test
	void stillAnswersAndAsksOnlyOnceWhenKisIsDown() {
		instrument(AssetClass.EQUITY, Region.KR);
		when(kis.fetchValuation(any(), any())).thenThrow(new IllegalStateException("KIS down"));
		when(kis.fetchDomesticDailyPrices(any(), any(), any())).thenThrow(new IllegalStateException("KIS down"));

		service.getInsight(1L);
		InstrumentInsightResponse insight = service.getInsight(1L);

		assertThat(insight.metrics().return20dPct()).isEqualByComparingTo("10");
		assertThat(insight.valuation()).isNull();
		assertThat(insight.marketComparison()).isNull();
		verify(kis, times(1)).fetchValuation(any(), any());
	}

	@Test
	void asksForOlderPricesUntilTheFirstPurchaseIsCovered() {
		LocalDate from = LAST_DAY.minusDays(150);
		when(kis.fetchDomesticDailyPrices(eq("069500"), any(), any())).thenAnswer(call -> {
			LocalDate start = call.getArgument(1);
			LocalDate end = call.getArgument(2);
			return IntStream.range(0, 100).mapToObj(end::minusDays).filter(date -> !date.isBefore(start))
					.map(date -> new KisDailyPrice(date, BigDecimal.TEN)).toList();
		});

		// Two pages of closed days and one look at the latest ones.
		assertThat(service.closes(Market.KRX, "069500", from)).containsKeys(from, LAST_DAY);
		verify(kis, times(3)).fetchDomesticDailyPrices(any(), any(), any());

		// A longer period asks only for what is older; a shorter one asks for nothing.
		LocalDate older = LAST_DAY.minusDays(200);
		assertThat(service.closes(Market.KRX, "069500", older)).containsKeys(older, LAST_DAY);
		assertThat(service.closes(Market.KRX, "069500", LAST_DAY.minusDays(30))).doesNotContainKey(from);
		verify(kis, times(4)).fetchDomesticDailyPrices(any(), any(), any());
	}

	@Test
	void asksForPastPricesAgainOnlyAfterAnotherDayHasClosed() {
		Clock clock = mock(Clock.class);
		when(clock.instant()).thenReturn(Instant.parse("2026-12-23T12:00:00Z"));
		InstrumentInsightService daily = new InstrumentInsightServiceImpl(instruments, prices,
				mock(LedgerTransactionRepository.class), mock(TossInvestClient.class), kis, clock);
		LocalDate from = LocalDate.of(2026, 12, 1);
		when(kis.fetchDomesticDailyPrices(eq("069500"), any(), any())).thenReturn(List.of(new KisDailyPrice(from, BigDecimal.TEN)));

		daily.closes(Market.KRX, "069500", from);
		when(clock.instant()).thenReturn(Instant.parse("2026-12-24T03:00:00Z"));
		daily.closes(Market.KRX, "069500", from);
		verify(kis, times(1)).fetchDomesticDailyPrices("069500", from.minusDays(10), LocalDate.of(2026, 12, 23));
		verify(kis, times(1)).fetchDomesticDailyPrices("069500", LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 24));

		when(clock.instant()).thenReturn(Instant.parse("2026-12-24T12:00:00Z"));
		daily.closes(Market.KRX, "069500", from);
		verify(kis, times(1)).fetchDomesticDailyPrices("069500", from.minusDays(10), LAST_DAY);
	}

	@Test
	void drawsEveryRangeForAStockWithoutStoredPrices() {
		instrument(AssetClass.BOND, Region.KR);
		when(prices.findTop60ByInstrumentIdOrderByPriceDateDesc(1L)).thenReturn(List.of());
		when(kis.fetchDomesticDailyPrices(eq("000001"), any(), any())).thenAnswer(call -> {
			LocalDate start = call.getArgument(1);
			LocalDate end = call.getArgument(2);
			return IntStream.range(0, 100).mapToObj(end::minusDays).filter(date -> !date.isBefore(start))
					.map(date -> new KisDailyPrice(date, BigDecimal.TEN, BigDecimal.TEN, new BigDecimal("12"), new BigDecimal("9"))).toList();
		});

		for (var expected : java.util.Map.of("3M", LAST_DAY.minusMonths(3), "6M", LAST_DAY.minusMonths(6),
				"1Y", LAST_DAY.minusYears(1), "ALL", LAST_DAY.minusYears(5)).entrySet()) {
			InstrumentInsightResponse insight = service.getInsight(1L, expected.getKey());
			assertThat(insight.candles().get(0).date()).as(expected.getKey()).isEqualTo(expected.getValue());
			assertThat(insight.candles().get(insight.candles().size() - 1).date()).isEqualTo(LAST_DAY);
			assertThat(insight.periodHigh()).isEqualByComparingTo("12");
		}
	}

	/** Flat, then 3% higher on the stock's last day and 50% higher on any day after it. */
	private void benchmark(String symbol, LocalDate lastDay) {
		List<KisDailyPrice> closes = IntStream.rangeClosed(0, 80).mapToObj(day -> lastDay.minusDays(80 - day))
				.map(date -> new KisDailyPrice(date, new BigDecimal(date.isAfter(LAST_DAY) ? "150" : date.equals(LAST_DAY) ? "103" : "100")))
				.toList();
		when(kis.fetchDomesticDailyPrices(eq(symbol), any(), any())).thenReturn(closes);
	}

	private void instrument(AssetClass assetClass, Region region) {
		Instrument instrument = mock(Instrument.class);
		when(instrument.getId()).thenReturn(1L);
		when(instrument.getSymbol()).thenReturn("000001");
		when(instrument.getMarket()).thenReturn(Market.KRX);
		when(instrument.getUnderlyingAssetClass()).thenReturn(assetClass);
		when(instrument.getExposureRegion()).thenReturn(region);
		when(instruments.findById(1L)).thenReturn(Optional.of(instrument));
	}
}
