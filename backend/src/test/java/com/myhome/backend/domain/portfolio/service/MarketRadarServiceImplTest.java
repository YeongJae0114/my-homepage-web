package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.myhome.backend.domain.portfolio.client.KisClient;
import com.myhome.backend.domain.portfolio.client.KisClient.KisDailyPrice;
import com.myhome.backend.domain.portfolio.client.KisClient.KisQuote;
import com.myhome.backend.domain.portfolio.dto.MarketRadarDtos.MarketRadarResponse;
import com.myhome.backend.domain.portfolio.dto.MarketRadarDtos.QuickWatchRequest;
import com.myhome.backend.domain.portfolio.dto.MarketRadarDtos.WatchlistItem;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.Instrument.AssetClass;
import com.myhome.backend.domain.portfolio.entity.Instrument.InstrumentType;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.entity.Instrument.Region;
import com.myhome.backend.domain.portfolio.entity.Instrument.TaxType;
import com.myhome.backend.domain.portfolio.entity.MarketDataSource;
import com.myhome.backend.domain.portfolio.entity.Price;
import com.myhome.backend.domain.portfolio.repository.AlertRuleRepository;
import com.myhome.backend.domain.portfolio.repository.InstrumentRepository;
import com.myhome.backend.domain.portfolio.repository.LedgerTransactionRepository;
import com.myhome.backend.domain.portfolio.repository.PriceRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class MarketRadarServiceImplTest {

	@Test
	void staleCacheReturnsImmediatelyAndRefreshesInBackground() throws Exception {
		Instant t0 = Instant.parse("2026-12-18T01:00:00Z");
		AtomicReference<Instant> nowRef = new AtomicReference<>(t0);
		Clock clock = mutableClock(nowRef);

		KisClient kisClient = mock(KisClient.class);
		InstrumentRepository instrumentRepo = mock(InstrumentRepository.class);
		PriceRepository priceRepo = mock(PriceRepository.class);
		LedgerTransactionRepository txRepo = mock(LedgerTransactionRepository.class);
		AlertRuleRepository alertRepo = mock(AlertRuleRepository.class);
		MarketDataService marketDataService = mock(MarketDataService.class);

		AtomicInteger spyCalls = new AtomicInteger(0);
		CountDownLatch secondCallStarted = new CountDownLatch(1);
		CountDownLatch allowSecondCallFinish = new CountDownLatch(1);

		when(kisClient.isConfigured()).thenReturn(true);
		when(kisClient.fetchOverseasIndex(anyString())).thenAnswer(inv -> {
			String symbol = inv.getArgument(0);
			if ("SPX".equals(symbol)) {
				int call = spyCalls.incrementAndGet();
				if (call == 1) {
					return new KisQuote(new BigDecimal("6000.00"), new BigDecimal("1.00"));
				}
				secondCallStarted.countDown();
				allowSecondCallFinish.await(3, TimeUnit.SECONDS);
				return new KisQuote(new BigDecimal("6120.00"), new BigDecimal("2.00"));
			}
			return new KisQuote(new BigDecimal("10000.00"), BigDecimal.ZERO);
		});
		when(kisClient.fetchDomesticIndex(anyString())).thenReturn(new KisQuote(new BigDecimal("2600.00"), BigDecimal.ZERO));
		when(kisClient.fetchOverseasQuote(any(), anyString())).thenReturn(new KisQuote(new BigDecimal("100.00"), BigDecimal.ZERO));
		when(kisClient.fetchDomesticQuote(anyString())).thenReturn(new KisQuote(new BigDecimal("50000"), BigDecimal.ZERO));
		when(kisClient.fetchDomesticTopTraded(anyInt())).thenReturn(List.of());
		when(kisClient.fetchOverseasTopTraded(any(), anyInt())).thenReturn(List.of());
		when(instrumentRepo.findAllByOrderByNameAsc()).thenReturn(List.of());
		when(txRepo.findAllByOrderByTradeDateAscIdAsc()).thenReturn(List.of());
		when(alertRepo.findByEnabledTrueOrderByIdAsc()).thenReturn(List.of());

		MarketRadarServiceImpl service = new MarketRadarServiceImpl(
				kisClient, instrumentRepo, priceRepo, txRepo, alertRepo, marketDataService, clock, 0L, true);
		try {
			// Initial cold fetch populates cache with SPX=6000
			MarketRadarResponse initial = service.getMarketRadar(false);
			assertThat(initial.usBenchmarks()).anyMatch(b -> "SPX".equals(b.symbol()) && b.price().compareTo(new BigDecimal("6000")) == 0);

			// Advance 11 minutes (past 10-min TTL): stale-while-revalidate must return 6000 IMMEDIATELY
			// even while the background refresh is blocked on allowSecondCallFinish!
			nowRef.set(t0.plusSeconds(11 * 60));
			MarketRadarResponse staleImmediate = service.getMarketRadar(false);
			assertThat(staleImmediate.usBenchmarks()).anyMatch(b -> "SPX".equals(b.symbol()) && b.price().compareTo(new BigDecimal("6000")) == 0);

			// Confirm background refresh actually started, then let it finish
			assertThat(secondCallStarted.await(3, TimeUnit.SECONDS)).isTrue();
			allowSecondCallFinish.countDown();

			// Poll briefly until background write swaps cachedRadar to 6120
			long deadline = System.currentTimeMillis() + 3000;
			BigDecimal updatedSpx = new BigDecimal("6000");
			while (System.currentTimeMillis() < deadline) {
				MarketRadarResponse next = service.getMarketRadar(false);
				updatedSpx = next.usBenchmarks().stream()
						.filter(b -> "SPX".equals(b.symbol()))
						.findFirst()
						.map(b -> b.price())
						.orElse(BigDecimal.ZERO);
				if (updatedSpx.compareTo(new BigDecimal("6120")) == 0) {
					break;
				}
				Thread.sleep(25);
			}
			assertThat(updatedSpx).isEqualByComparingTo("6120");
		} finally {
			service.shutdown();
		}
	}

	@Test
	void quickAddWatchBackfillsHistoryAndUsesBatchPriceQueryWithoutNPlusOne() {
		Instant now = Instant.parse("2026-12-18T02:00:00Z"); // 2026-12-18 11:00 KST (Friday)
		Clock clock = Clock.fixed(now, ZoneOffset.UTC);

		KisClient kisClient = mock(KisClient.class);
		InstrumentRepository instrumentRepo = mock(InstrumentRepository.class);
		PriceRepository priceRepo = mock(PriceRepository.class);
		LedgerTransactionRepository txRepo = mock(LedgerTransactionRepository.class);
		AlertRuleRepository alertRepo = mock(AlertRuleRepository.class);
		MarketDataService marketDataService = mock(MarketDataService.class);

		Instrument nvda = Instrument.builder()
				.symbol("NVDA")
				.name("엔비디아")
				.market(Market.NASDAQ)
				.tradingCurrency("USD")
				.instrumentType(InstrumentType.STOCK)
				.underlyingAssetClass(AssetClass.EQUITY)
				.exposureRegion(Region.US)
				.fxHedged(false)
				.taxType(TaxType.FOREIGN_STOCK)
				.active(true)
				.watched(true)
				.watchMemo("AI 대장주")
				.build();
		ReflectionTestUtils.setField(nvda, "id", 77L);

		when(kisClient.isConfigured()).thenReturn(true);
		when(instrumentRepo.findByMarketAndSymbol(Market.NASDAQ, "NVDA")).thenReturn(Optional.empty());
		when(instrumentRepo.findByWatchedTrueAndActiveTrueOrderByMarketAscNameAsc()).thenReturn(List.of());
		when(instrumentRepo.save(any(Instrument.class))).thenReturn(nvda);
		when(instrumentRepo.findAllByOrderByNameAsc()).thenReturn(List.of(nvda));
		when(txRepo.findAllByOrderByTradeDateAscIdAsc()).thenReturn(List.of());
		when(alertRepo.findByEnabledTrueOrderByIdAsc()).thenReturn(List.of());

		when(kisClient.fetchOverseasQuote(Market.NASDAQ, "NVDA"))
				.thenReturn(new KisQuote(new BigDecimal("140.00"), new BigDecimal("2.94")));
		when(marketDataService.finalizedPriceDatesBetween(eq(77L), any(), any())).thenReturn(Set.of());
		when(kisClient.fetchOverseasDailyPrices(eq(Market.NASDAQ), eq("NVDA"), any(), any())).thenReturn(List.of(
				new KisDailyPrice(LocalDate.of(2026, 12, 16), new BigDecimal("136.00")),
				new KisDailyPrice(LocalDate.of(2026, 12, 17), new BigDecimal("140.00"))));

		Price latest = new Price(77L, LocalDate.of(2026, 12, 17));
		latest.record(new BigDecimal("140.00"), MarketDataSource.KIS, true, LocalDateTime.now());
		Price prev = new Price(77L, LocalDate.of(2026, 12, 16));
		prev.record(new BigDecimal("136.00"), MarketDataSource.KIS, true, LocalDateTime.now());
		when(priceRepo.findByInstrumentIdInAndPriceDateGreaterThanEqualOrderByInstrumentIdAscPriceDateDesc(anyCollection(), any()))
				.thenReturn(List.of(latest, prev));

		MarketRadarServiceImpl service = new MarketRadarServiceImpl(
				kisClient, instrumentRepo, priceRepo, txRepo, alertRepo, marketDataService, clock, 0L, false);

		WatchlistItem added = service.quickAddWatch(new QuickWatchRequest("nvda", "엔비디아", Market.NASDAQ, InstrumentType.STOCK, "AI 대장주", null, null, null, null));

		assertThat(added.symbol()).isEqualTo("NVDA");
		assertThat(added.closePrice()).isEqualByComparingTo("140");
		assertThat(added.dailyChangePct()).isEqualByComparingTo("2.94");
		// Verified immediate 60-day candle backfill ran
		verify(kisClient, times(1)).fetchOverseasDailyPrices(eq(Market.NASDAQ), eq("NVDA"), any(), any());
		verify(marketDataService, atLeastOnce()).recordCollectedPrice(eq(77L), eq(LocalDate.of(2026, 12, 16)), eq(new BigDecimal("136.00")), eq(true), eq(false));
		// Verified batch price query used (no legacy N+1 findTop60 call)
		verify(priceRepo, times(1)).findByInstrumentIdInAndPriceDateGreaterThanEqualOrderByInstrumentIdAscPriceDateDesc(anyCollection(), any());
		verify(priceRepo, never()).findTop60ByInstrumentIdOrderByPriceDateDesc(anyLong());
	}

	private static Clock mutableClock(AtomicReference<Instant> ref) {
		return new Clock() {
			@Override
			public ZoneId getZone() {
				return ZoneOffset.UTC;
			}

			@Override
			public Clock withZone(ZoneId zone) {
				return this;
			}

			@Override
			public Instant instant() {
				return ref.get();
			}
		};
	}
}
