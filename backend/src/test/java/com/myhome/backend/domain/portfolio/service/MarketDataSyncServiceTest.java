package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.myhome.backend.domain.portfolio.client.IntegrationStatus;
import com.myhome.backend.domain.portfolio.client.KeximFxClient;
import com.myhome.backend.domain.portfolio.client.KisClient;
import com.myhome.backend.domain.portfolio.client.TossInvestClient;
import com.myhome.backend.domain.portfolio.client.KisClient.KisDailyPrice;
import com.myhome.backend.domain.portfolio.client.KisClient.KisQuote;
import com.myhome.backend.domain.portfolio.config.PortfolioProperties;
import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.FxSyncResponse;
import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.PriceBackfillResponse;
import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.PriceSyncResponse;
import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.PriceSyncScope;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.Instrument.AssetClass;
import com.myhome.backend.domain.portfolio.entity.Instrument.InstrumentType;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.entity.MarketDataSource;
import com.myhome.backend.domain.portfolio.entity.Instrument.PriceSource;
import com.myhome.backend.domain.portfolio.entity.Instrument.Region;
import com.myhome.backend.domain.portfolio.entity.Instrument.TaxType;
import com.myhome.backend.domain.portfolio.service.MarketDataSyncServiceImpl.TradingSession;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

class MarketDataSyncServiceTest {

	private static final PortfolioProperties PROPERTIES = PortfolioProperties.of(
			Duration.ofSeconds(5),
			Duration.ofSeconds(15),
			new PortfolioProperties.Kis("https://kis.test", "key", "secret"),
			new PortfolioProperties.Kexim("https://kexim.test", "key"));

	@Test
	void clampsTradingDatesForWeekendsAndPreMarketHours() {
		// Saturday 2026-12-19 12:00 KST -> Friday 2026-12-18 (finalized)
		Instant satKst = ZonedDateTime.parse("2026-12-19T12:00:00+09:00").toInstant();
		assertThat(MarketDataSyncServiceImpl.domesticSession(satKst))
				.isEqualTo(new TradingSession(LocalDate.of(2026, 12, 18), true));

		// Wednesday 2026-12-16 14:00 KST (= 00:00 EST in NY, before US market opens)
		Instant wedAfternoonKst = ZonedDateTime.parse("2026-12-16T14:00:00+09:00").toInstant();
		assertThat(MarketDataSyncServiceImpl.domesticSession(wedAfternoonKst))
				.isEqualTo(new TradingSession(LocalDate.of(2026, 12, 16), false));
		assertThat(MarketDataSyncServiceImpl.usSession(wedAfternoonKst))
				.isEqualTo(new TradingSession(LocalDate.of(2026, 12, 15), true));

		// Wednesday 2026-12-16 15:40 KST -> KRX close finalized
		Instant wedCloseKst = ZonedDateTime.parse("2026-12-16T15:40:00+09:00").toInstant();
		assertThat(MarketDataSyncServiceImpl.domesticSession(wedCloseKst))
				.isEqualTo(new TradingSession(LocalDate.of(2026, 12, 16), true));

		// Monday 2026-12-14 08:00 EST (pre-open) -> Friday 2026-12-11 (finalized)
		Instant monPreOpenNy = ZonedDateTime.parse("2026-12-14T08:00:00-05:00").toInstant();
		assertThat(MarketDataSyncServiceImpl.usSession(monPreOpenNy))
				.isEqualTo(new TradingSession(LocalDate.of(2026, 12, 11), true));

		// Monday 2026-12-14 11:00 EST (intraday) -> Monday 2026-12-14 (not finalized)
		Instant monIntradayNy = ZonedDateTime.parse("2026-12-14T11:00:00-05:00").toInstant();
		assertThat(MarketDataSyncServiceImpl.usSession(monIntradayNy))
				.isEqualTo(new TradingSession(LocalDate.of(2026, 12, 14), false));

		// KRX holiday (2026-02-17 Seollal Tue 14:00 KST) -> Fri 2026-02-13 (finalized)
		Instant seollalKst = ZonedDateTime.parse("2026-02-17T14:00:00+09:00").toInstant();
		assertThat(MarketDataSyncServiceImpl.domesticSession(seollalKst))
				.isEqualTo(new TradingSession(LocalDate.of(2026, 2, 13), true));

		// KRX pre-open (Wed 2026-12-16 08:30 KST) -> Tue 2026-12-15 (finalized)
		Instant krPreOpen = ZonedDateTime.parse("2026-12-16T08:30:00+09:00").toInstant();
		assertThat(MarketDataSyncServiceImpl.domesticSession(krPreOpen))
				.isEqualTo(new TradingSession(LocalDate.of(2026, 12, 15), true));

		// US observed holiday (Fri 2026-07-03 13:00 EDT) -> Thu 2026-07-02 (finalized)
		Instant usHoliday = ZonedDateTime.parse("2026-07-03T13:00:00-04:00").toInstant();
		assertThat(MarketDataSyncServiceImpl.usSession(usHoliday))
				.isEqualTo(new TradingSession(LocalDate.of(2026, 7, 2), true));
	}

	@Test
	void backfillPricesOnlyFetchesMissingTradingDaysAndSkipsUpToDateInstruments() {
		KisClient kisClient = mock(KisClient.class);
		KeximFxClient keximClient = mock(KeximFxClient.class);
		MarketDataService marketDataService = mock(MarketDataService.class);
		IntegrationStatus status = new IntegrationStatus();
		// Wed 2026-12-16 17:45 KST (KRX already closed for 12-16)
		Clock clock = Clock.fixed(ZonedDateTime.parse("2026-12-16T17:45:00+09:00").toInstant(), ZoneOffset.UTC);

		Instrument kodex = instrument(1L, "069500", "KODEX 200", Market.KRX);
		Instrument tiger = instrument(2L, "360750", "TIGER S&P500", Market.KRX);

		when(kisClient.isConfigured()).thenReturn(true);
		when(marketDataService.collectionTargets(true)).thenReturn(List.of(kodex, tiger));
		when(marketDataService.collectionTargets(false)).thenReturn(List.of());

		// Lookback 5 days: 2026-12-12 (Sat) .. 2026-12-16 (Wed) -> trading days: 12-14, 12-15, 12-16
		// kodex is missing 12-15 only; tiger already has all 3 days
		when(marketDataService.finalizedPriceDatesBetween(1L, LocalDate.of(2026, 12, 12), LocalDate.of(2026, 12, 16)))
				.thenReturn(Set.of(LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 16)));
		when(marketDataService.finalizedPriceDatesBetween(2L, LocalDate.of(2026, 12, 12), LocalDate.of(2026, 12, 16)))
				.thenReturn(Set.of(LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 16)));

		when(kisClient.fetchDomesticDailyPrices("069500", LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 15)))
				.thenReturn(List.of(new KisDailyPrice(LocalDate.of(2026, 12, 15), new BigDecimal("34900"))));
		when(marketDataService.recordCollectedPrice(1L, LocalDate.of(2026, 12, 15), new BigDecimal("34900"), true, false))
				.thenReturn(true);

		MarketDataSyncServiceImpl service = new MarketDataSyncServiceImpl(
				kisClient, keximClient, marketDataService, status, PROPERTIES, clock, 0L);

		PriceBackfillResponse response = service.backfillPricesOnDemand(5);

		assertThat(response.checkedInstruments()).isEqualTo(2);
		assertThat(response.backfilledInstruments()).isEqualTo(1);
		assertThat(response.savedPriceRows()).isEqualTo(1);
		assertThat(response.failedCount()).isZero();
		verify(kisClient).fetchDomesticDailyPrices("069500", LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 15));
		verify(kisClient, never()).fetchDomesticDailyPrices(eq("360750"), any(), any());
	}

	@Test
	void storesNoFlatDayOnAHolidayTheCalendarDoesNotList() {
		KisClient kisClient = mock(KisClient.class);
		MarketDataService marketDataService = mock(MarketDataService.class);
		TossInvestClient toss = mock(TossInvestClient.class);
		ZonedDateTime friday = ZonedDateTime.parse("2027-03-05T11:00:00+09:00[Asia/Seoul]");
		when(kisClient.isConfigured()).thenReturn(true);
		when(marketDataService.collectionTargets(true)).thenReturn(List.of(instrument(1L, "069500", "KODEX 200", Market.KRX)));
		when(kisClient.fetchDomesticQuote("069500")).thenReturn(new KisQuote(new BigDecimal("34900"), null));
		when(toss.krLastBusinessDay(LocalDate.of(2027, 3, 5))).thenReturn(LocalDate.of(2027, 3, 4));
		MarketDataSyncServiceImpl service = new MarketDataSyncServiceImpl(kisClient, mock(KeximFxClient.class), marketDataService,
				new IntegrationStatus(), PROPERTIES, Clock.fixed(friday.toInstant(), ZoneOffset.UTC), 0L);
		service.setTossClient(toss);

		service.collectScheduledSession(Market.KRX, friday);
		verify(kisClient, never()).fetchDomesticQuote(any());

		service.syncPricesOnDemand(PriceSyncScope.KR, false);
		verify(marketDataService).recordCollectedPrice(1L, LocalDate.of(2027, 3, 4), new BigDecimal("34900"), true, false);
	}

	@Test
	void pricesAStockAsSoonAsItIsBoughtEvenWhileItsMarketIsClosed() {
		KisClient kisClient = mock(KisClient.class);
		KeximFxClient keximClient = mock(KeximFxClient.class);
		MarketDataService marketDataService = mock(MarketDataService.class);
		Clock noonInSeoul = Clock.fixed(ZonedDateTime.parse("2026-12-30T12:00:00+09:00").toInstant(), ZoneOffset.UTC);
		when(marketDataService.collectionTargets(false)).thenReturn(List.of(instrument(3L, "NVDA", "Nvidia", Market.NASDAQ)));
		when(marketDataService.heldForeignCurrencies()).thenReturn(Set.of("USD"));
		when(kisClient.fetchOverseasQuote(Market.NASDAQ, "NVDA")).thenReturn(new KisQuote(new BigDecimal("141.85"), null));
		when(keximClient.isConfigured()).thenReturn(true);
		when(keximClient.fetchRates(LocalDate.of(2026, 12, 30))).thenReturn(Map.of("USD", new BigDecimal("1450")));

		new MarketDataSyncServiceImpl(kisClient, keximClient, marketDataService, new IntegrationStatus(), PROPERTIES, noonInSeoul, 0L)
				.priceNewHolding(3L);

		verify(marketDataService).recordCollectedPrice(3L, LocalDate.of(2026, 12, 29), new BigDecimal("141.85"), true, false);
		verify(marketDataService).recordCollectedFx("USD", LocalDate.of(2026, 12, 30), new BigDecimal("1450"), MarketDataSource.KEXIM, false);
	}

	@Test
	void onDemandPriceSyncRecordsResultsProtectsManualRowsAndCapturesFailures() {
		KisClient kisClient = mock(KisClient.class);
		KeximFxClient keximClient = mock(KeximFxClient.class);
		MarketDataService marketDataService = mock(MarketDataService.class);
		IntegrationStatus status = new IntegrationStatus();
		Clock clock = Clock.fixed(ZonedDateTime.parse("2026-12-16T14:00:00+09:00").toInstant(), ZoneOffset.UTC);

		Instrument kodex = instrument(1L, "069500", "KODEX 200", Market.KRX);
		Instrument tiger = instrument(2L, "360750", "TIGER S&P500", Market.KRX);
		Instrument apple = instrument(3L, "AAPL", "Apple", Market.NASDAQ);

		when(kisClient.isConfigured()).thenReturn(true);
		when(marketDataService.collectionTargets(true)).thenReturn(List.of(kodex, tiger));
		when(marketDataService.collectionTargets(false)).thenReturn(List.of(apple));
		when(kisClient.fetchDomesticPrice("069500")).thenReturn(new BigDecimal("35000"));
		when(kisClient.fetchDomesticPrice("360750")).thenThrow(new IllegalStateException("KIS 360750: 조회 오류"));
		when(kisClient.fetchOverseasPrice(Market.NASDAQ, "AAPL")).thenReturn(new BigDecimal("230.50"));

		when(marketDataService.recordCollectedPrice(1L, LocalDate.of(2026, 12, 16), new BigDecimal("35000"), false, false))
				.thenReturn(true);
		when(marketDataService.recordCollectedPrice(3L, LocalDate.of(2026, 12, 15), new BigDecimal("230.50"), true, false))
				.thenReturn(false); // manual row kept

		MarketDataSyncServiceImpl service = new MarketDataSyncServiceImpl(
				kisClient, keximClient, marketDataService, status, PROPERTIES, clock, 0L);

		PriceSyncResponse response = service.syncPricesOnDemand(PriceSyncScope.ALL, false);

		assertThat(response.targetCount()).isEqualTo(3);
		assertThat(response.savedCount()).isEqualTo(1);
		assertThat(response.skippedManualCount()).isEqualTo(1);
		assertThat(response.failedCount()).isEqualTo(1);
		assertThat(response.timedOut()).isFalse();
		assertThat(response.failures()).hasSize(1);
		assertThat(response.failures().get(0).symbol()).isEqualTo("360750");
	}

	@Test
	void onDemandFxSyncWalksBackToLatestPublishedBusinessDay() {
		KisClient kisClient = mock(KisClient.class);
		KeximFxClient keximClient = mock(KeximFxClient.class);
		MarketDataService marketDataService = mock(MarketDataService.class);
		IntegrationStatus status = new IntegrationStatus();
		// Saturday 2026-12-19 10:00 KST -> clamps to Fri 12-18 (empty holiday), falls back to Thu 12-17
		Clock clock = Clock.fixed(ZonedDateTime.parse("2026-12-19T10:00:00+09:00").toInstant(), ZoneOffset.UTC);

		when(keximClient.isConfigured()).thenReturn(true);
		when(marketDataService.heldForeignCurrencies()).thenReturn(Set.of("USD"));
		when(keximClient.fetchRates(LocalDate.of(2026, 12, 18))).thenReturn(Map.of());
		when(keximClient.fetchRates(LocalDate.of(2026, 12, 17))).thenReturn(Map.of("USD", new BigDecimal("1410.50")));
		when(marketDataService.recordCollectedFx("USD", LocalDate.of(2026, 12, 17), new BigDecimal("1410.50"), MarketDataSource.KEXIM, false))
				.thenReturn(true);

		MarketDataSyncServiceImpl service = new MarketDataSyncServiceImpl(
				kisClient, keximClient, marketDataService, status, PROPERTIES, clock, 0L);

		FxSyncResponse response = service.syncFxRatesOnDemand(false);

		assertThat(response.rateDate()).isEqualTo(LocalDate.of(2026, 12, 17));
		assertThat(response.savedCount()).isEqualTo(1);
		verify(marketDataService).recordCollectedFx("USD", LocalDate.of(2026, 12, 17), new BigDecimal("1410.50"), MarketDataSource.KEXIM, false);

		// With the live rate available the daily one is not asked for; when it fails, the daily one steps in.
		when(kisClient.isConfigured()).thenReturn(true);
		when(kisClient.fetchWonPerDollar()).thenReturn(new KisQuote(new BigDecimal("1412.30"), null));
		assertThat(service.syncFxRatesOnDemand(false).rateDate()).isEqualTo(LocalDate.of(2026, 12, 19));
		verify(marketDataService).recordCollectedFx("USD", LocalDate.of(2026, 12, 19), new BigDecimal("1412.30"), MarketDataSource.KIS, false);
		when(kisClient.fetchWonPerDollar()).thenThrow(new IllegalStateException("KIS down"));
		assertThat(service.syncFxRatesOnDemand(false).rateDate()).isEqualTo(LocalDate.of(2026, 12, 17));
	}

	@Test
	void rejectsUnconfiguredAndConcurrentOnDemandSyncs() throws Exception {
		KisClient kisClient = mock(KisClient.class);
		KeximFxClient keximClient = mock(KeximFxClient.class);
		MarketDataService marketDataService = mock(MarketDataService.class);
		IntegrationStatus status = new IntegrationStatus();
		Clock clock = Clock.fixed(ZonedDateTime.parse("2026-12-16T14:00:00+09:00").toInstant(), ZoneOffset.UTC);

		MarketDataSyncServiceImpl service = new MarketDataSyncServiceImpl(
				kisClient, keximClient, marketDataService, status, PROPERTIES, clock, 0L);

		when(kisClient.isConfigured()).thenReturn(false);
		assertThatThrownBy(() -> service.syncPricesOnDemand(PriceSyncScope.ALL, false))
				.isInstanceOf(ResponseStatusException.class)
				.extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
				.isEqualTo(HttpStatus.BAD_REQUEST);

		// Concurrent execution returns 409 Conflict
		when(kisClient.isConfigured()).thenReturn(true);
		Instrument kodex = instrument(1L, "069500", "KODEX 200", Market.KRX);
		when(marketDataService.collectionTargets(true)).thenReturn(List.of(kodex));
		when(marketDataService.collectionTargets(false)).thenReturn(List.of());
		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		when(kisClient.fetchDomesticPrice("069500")).thenAnswer(invocation -> {
			entered.countDown();
			release.await(5, TimeUnit.SECONDS);
			return new BigDecimal("35000");
		});
		when(marketDataService.recordCollectedPrice(eq(1L), any(), any(), anyBoolean(), eq(false))).thenReturn(true);

		ExecutorService executor = Executors.newSingleThreadExecutor();
		try {
			Future<PriceSyncResponse> first = executor.submit(() -> service.syncPricesOnDemand(PriceSyncScope.KR, false));
			assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

			assertThatThrownBy(() -> service.syncPricesOnDemand(PriceSyncScope.KR, false))
					.isInstanceOf(ResponseStatusException.class)
					.extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
					.isEqualTo(HttpStatus.CONFLICT);

			release.countDown();
			assertThat(first.get(5, TimeUnit.SECONDS).savedCount()).isEqualTo(1);
		} finally {
			release.countDown();
			executor.shutdownNow();
		}
	}

	@Test
	void onlyScheduledCollectionReportsATotalFailure() {
		KisClient kisClient = mock(KisClient.class);
		MarketDataService marketDataService = mock(MarketDataService.class);
		AlertService alertService = mock(AlertService.class);
		ZonedDateTime open = ZonedDateTime.parse("2026-12-16T14:00:00+09:00[Asia/Seoul]");
		when(kisClient.isConfigured()).thenReturn(true);
		when(marketDataService.collectionTargets(true)).thenReturn(List.of(
				instrument(1L, "069500", "KODEX 200", Market.KRX), instrument(2L, "360750", "TIGER S&P500", Market.KRX)));
		when(kisClient.fetchDomesticPrice(any())).thenThrow(new IllegalStateException("KIS 점검"));
		MarketDataSyncServiceImpl service = new MarketDataSyncServiceImpl(kisClient, mock(KeximFxClient.class),
				marketDataService, new IntegrationStatus(), PROPERTIES, alertService, Clock.fixed(open.toInstant(), ZoneOffset.UTC), 0L);

		service.syncPricesOnDemand(PriceSyncScope.KR, false);
		verify(alertService, never()).trackCollection(any(), anyBoolean(), any());
		service.collectScheduledSession(Market.KRX, open);
		verify(alertService).trackCollection("국내", true, "KIS 점검");

		org.mockito.Mockito.doReturn(new BigDecimal("35000")).when(kisClient).fetchDomesticPrice("069500");
		service.collectScheduledSession(Market.KRX, open);
		verify(alertService).trackCollection("국내", false, "KIS 점검"); // one symbol still failing is not an outage
	}

	private static Instrument instrument(Long id, String symbol, String name, Market market) {
		Instrument entity = Instrument.builder()
				.symbol(symbol)
				.name(name)
				.market(market)
				.tradingCurrency(market == Market.KRX ? "KRW" : "USD")
				.instrumentType(InstrumentType.ETF)
				.underlyingAssetClass(AssetClass.EQUITY)
				.exposureRegion(market == Market.KRX ? Region.KR : Region.US)
				.fxHedged(false)
				.taxType(TaxType.DOMESTIC_EQUITY_ETF)
				.priceSource(PriceSource.KIS)
				.active(true)
				.build();
		ReflectionTestUtils.setField(entity, "id", id);
		return entity;
	}
}
