package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.client.IntegrationStatus;
import com.myhome.backend.domain.portfolio.client.KeximFxClient;
import com.myhome.backend.domain.portfolio.client.KisClient;
import com.myhome.backend.domain.portfolio.client.KisClient.KisQuote;
import com.myhome.backend.domain.portfolio.config.PortfolioProperties;
import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.FxSyncResponse;
import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.PriceSyncResponse;
import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.PriceSyncScope;
import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.SyncFailure;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.service.AlertService.QuotedInstrument;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Shared orchestrator for scheduled and on-demand KIS price / KEXIM FX syncs.
 * Enforces single-flight execution, trading-date clamping (weekends / pre-market US),
 * KEXIM business-day lookback on manual runs, and a total deadline so Vercel/Nginx proxies never 504.
 */
@Slf4j
@Service
public class MarketDataSyncServiceImpl implements MarketDataSyncService {

	private static final ZoneId SEOUL_ZONE = ZoneId.of("Asia/Seoul");
	private static final ZoneId NEW_YORK_ZONE = ZoneId.of("America/New_York");
	private static final LocalTime KRX_CLOSE = LocalTime.of(15, 30);
	private static final LocalTime US_OPEN = LocalTime.of(9, 30);
	private static final LocalTime US_CLOSE = LocalTime.of(16, 0);
	private static final int KEXIM_LOOKBACK_DAYS = 5;
	private static final long DEFAULT_CALL_INTERVAL_MILLIS = 350L;

	private final KisClient kisClient;
	private final KeximFxClient keximFxClient;
	private final MarketDataService marketDataService;
	private final IntegrationStatus integrationStatus;
	private final PortfolioProperties properties;
	private final AlertService alertService;
	private final Clock clock;
	private final long callIntervalMillis;
	private final AtomicBoolean priceSyncing = new AtomicBoolean(false);
	private final AtomicBoolean fxSyncing = new AtomicBoolean(false);
	private final Set<String> warnedUnconfigured = ConcurrentHashMap.newKeySet();

	@Autowired
	public MarketDataSyncServiceImpl(
			KisClient kisClient,
			KeximFxClient keximFxClient,
			MarketDataService marketDataService,
			IntegrationStatus integrationStatus,
			PortfolioProperties properties,
			AlertService alertService
	) {
		this(kisClient, keximFxClient, marketDataService, integrationStatus, properties, alertService,
				Clock.systemUTC(), DEFAULT_CALL_INTERVAL_MILLIS);
	}

	public MarketDataSyncServiceImpl(
			KisClient kisClient,
			KeximFxClient keximFxClient,
			MarketDataService marketDataService,
			IntegrationStatus integrationStatus,
			PortfolioProperties properties
	) {
		this(kisClient, keximFxClient, marketDataService, integrationStatus, properties, null,
				Clock.systemUTC(), DEFAULT_CALL_INTERVAL_MILLIS);
	}

	MarketDataSyncServiceImpl(
			KisClient kisClient,
			KeximFxClient keximFxClient,
			MarketDataService marketDataService,
			IntegrationStatus integrationStatus,
			PortfolioProperties properties,
			Clock clock,
			long callIntervalMillis
	) {
		this(kisClient, keximFxClient, marketDataService, integrationStatus, properties, null,
				clock, callIntervalMillis);
	}

	MarketDataSyncServiceImpl(
			KisClient kisClient,
			KeximFxClient keximFxClient,
			MarketDataService marketDataService,
			IntegrationStatus integrationStatus,
			PortfolioProperties properties,
			AlertService alertService,
			Clock clock,
			long callIntervalMillis
	) {
		this.kisClient = kisClient;
		this.keximFxClient = keximFxClient;
		this.marketDataService = marketDataService;
		this.integrationStatus = integrationStatus;
		this.properties = properties;
		this.alertService = alertService;
		this.clock = clock;
		this.callIntervalMillis = callIntervalMillis;
	}

	@Override
	public PriceSyncResponse syncPricesOnDemand(PriceSyncScope scope, boolean force) {
		PriceSyncScope effectiveScope = scope == null ? PriceSyncScope.ALL : scope;
		if (!kisClient.isConfigured()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "KIS API 키가 설정되지 않았습니다");
		}
		if (!priceSyncing.compareAndSet(false, true)) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "시세 동기화가 이미 진행 중입니다. 잠시 후 다시 시도하세요.");
		}
		try {
			return runPriceSync(effectiveScope, force, true, clock.instant());
		} finally {
			priceSyncing.set(false);
		}
	}

	@Override
	public FxSyncResponse syncFxRatesOnDemand(boolean force) {
		if (!keximFxClient.isConfigured()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "수출입은행 환율 API 키가 설정되지 않았습니다");
		}
		if (!fxSyncing.compareAndSet(false, true)) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "환율 동기화가 이미 진행 중입니다. 잠시 후 다시 시도하세요.");
		}
		try {
			return runFxSync(force, true);
		} finally {
			fxSyncing.set(false);
		}
	}

	@Override
	public void collectScheduledSession(Market market, ZonedDateTime now) {
		if (!readyForSchedule(IntegrationStatus.KIS, kisClient.isConfigured())) {
			return;
		}
		if (!PortfolioMarketHours.collectionDue(market, now)) {
			return;
		}
		if (!priceSyncing.compareAndSet(false, true)) {
			log.info("Skipping scheduled KIS session collection ({}): another sync is already running.", market);
			return;
		}
		try {
			PriceSyncScope scope = market == Market.KRX ? PriceSyncScope.KR : PriceSyncScope.US;
			runPriceSync(scope, false, false, now.toInstant());
		} finally {
			priceSyncing.set(false);
		}
	}

	@Override
	public void collectScheduledPrices(PriceSyncScope scope) {
		if (!readyForSchedule(IntegrationStatus.KIS, kisClient.isConfigured())) {
			return;
		}
		if (!priceSyncing.compareAndSet(false, true)) {
			log.info("Skipping scheduled KIS collection ({}): another sync is already running.", scope);
			return;
		}
		try {
			runPriceSync(scope, false, false, clock.instant());
		} finally {
			priceSyncing.set(false);
		}
	}

	@Override
	public void collectScheduledFxRates() {
		if (!readyForSchedule(IntegrationStatus.KEXIM, keximFxClient.isConfigured())) {
			return;
		}
		if (!fxSyncing.compareAndSet(false, true)) {
			log.info("Skipping scheduled KEXIM collection: another sync is already running.");
			return;
		}
		try {
			runFxSync(false, false);
		} finally {
			fxSyncing.set(false);
		}
	}

	private PriceSyncResponse runPriceSync(PriceSyncScope scope, boolean force, boolean manualTrigger, Instant referenceTime) {
		Instant deadline = manualTrigger ? clock.instant().plus(properties.effectiveSyncDeadline()) : Instant.MAX;
		TradingSession krSession = domesticSession(referenceTime);
		TradingSession usSession = usSession(referenceTime);

		List<Instrument> targets = new ArrayList<>();
		if (scope == PriceSyncScope.ALL || scope == PriceSyncScope.KR) {
			targets.addAll(marketDataService.collectionTargets(true));
		}
		if (scope == PriceSyncScope.ALL || scope == PriceSyncScope.US) {
			targets.addAll(marketDataService.collectionTargets(false));
		}

		int saved = 0;
		int skippedManual = 0;
		List<SyncFailure> failures = new ArrayList<>();
		List<QuotedInstrument> collectedQuotes = new ArrayList<>();
		boolean timedOut = false;

		for (int i = 0; i < targets.size(); i++) {
			if (manualTrigger && !clock.instant().isBefore(deadline)) {
				timedOut = true;
				break;
			}
			Instrument instrument = targets.get(i);
			boolean domestic = instrument.getMarket() == Market.KRX;
			TradingSession session = domestic ? krSession : usSession;
			try {
				KisQuote quote = domestic
						? kisClient.fetchDomesticQuote(instrument.getSymbol())
						: kisClient.fetchOverseasQuote(instrument.getMarket(), instrument.getSymbol());
				BigDecimal price = quote != null ? quote.price()
						: (domestic
								? kisClient.fetchDomesticPrice(instrument.getSymbol())
								: kisClient.fetchOverseasPrice(instrument.getMarket(), instrument.getSymbol()));
				BigDecimal dailyChangePct = quote == null ? null : quote.dailyChangePct();
				if (marketDataService.recordCollectedPrice(
						instrument.getId(), session.tradingDate(), price, session.finalized(), force)) {
					saved++;
				} else {
					skippedManual++;
				}
				collectedQuotes.add(new QuotedInstrument(instrument, price, dailyChangePct));
			} catch (RuntimeException exception) {
				String reason = exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
				failures.add(new SyncFailure(instrument.getId(), instrument.getSymbol(), instrument.getName(), reason));
				log.warn("KIS price failed for {}: {}", instrument.getSymbol(), reason);
			}
			if (i + 1 < targets.size()) {
				pause();
			}
		}

		if (alertService != null && !collectedQuotes.isEmpty()) {
			try {
				alertService.evaluateQuotes(collectedQuotes);
			} catch (RuntimeException exception) {
				log.warn("Alert evaluation failed after KIS sync: {}", exception.getMessage());
			}
		}

		String label = switch (scope) {
			case KR -> "국내 " + krSession.tradingDate();
			case US -> "해외 " + usSession.tradingDate();
			case ALL -> "전체";
		};
		String result = "%s: 저장 %d, 실패 %d, 수동값 유지 %d%s"
				.formatted(label, saved, failures.size(), skippedManual, timedOut ? " (시간 제한으로 일부 중단)" : "");
		integrationStatus.record(IntegrationStatus.KIS, true, result);
		log.info("KIS collection: {}", result);

		return new PriceSyncResponse(
				scope,
				targets.size(),
				saved,
				skippedManual,
				failures.size(),
				timedOut,
				failures,
				OffsetDateTime.ofInstant(clock.instant(), SEOUL_ZONE));
	}

	private FxSyncResponse runFxSync(boolean force, boolean manualTrigger) {
		Set<String> currencies = marketDataService.heldForeignCurrencies();
		OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), SEOUL_ZONE);
		if (currencies.isEmpty()) {
			String message = "보유 외화 종목 없음";
			integrationStatus.record(IntegrationStatus.KEXIM, true, message);
			return new FxSyncResponse(null, 0, 0, 0, message, now);
		}

		LocalDate today = now.toLocalDate();
		try {
			FxLookup lookup = manualTrigger ? fetchLatestFxRates(today) : fetchSingleDayFxRates(today);
			if (lookup.rates().isEmpty()) {
				String message = "고시 환율 없음 (휴일 또는 고시 전)";
				integrationStatus.record(IntegrationStatus.KEXIM, true, message);
				return new FxSyncResponse(null, currencies.size(), 0, 0, message, OffsetDateTime.ofInstant(clock.instant(), SEOUL_ZONE));
			}

			int saved = 0;
			int skippedManual = 0;
			for (String currency : currencies) {
				BigDecimal rate = lookup.rates().get(currency);
				if (rate == null) {
					continue;
				}
				if (marketDataService.recordCollectedFx(currency, lookup.date(), rate, force)) {
					saved++;
				} else {
					skippedManual++;
				}
			}
			String message = "환율 %s: %d/%d 저장%s".formatted(
					lookup.date(), saved, currencies.size(),
					skippedManual > 0 ? " (수동값 유지 " + skippedManual + ")" : "");
			integrationStatus.record(IntegrationStatus.KEXIM, true, message);
			log.info("KEXIM collection: {}", message);
			return new FxSyncResponse(
					lookup.date(), currencies.size(), saved, skippedManual, message,
					OffsetDateTime.ofInstant(clock.instant(), SEOUL_ZONE));
		} catch (RuntimeException exception) {
			String reason = exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
			integrationStatus.record(IntegrationStatus.KEXIM, true, "실패: " + reason);
			log.warn("KEXIM collection failed: {}", reason);
			if (manualTrigger) {
				throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "환율 조회에 실패했습니다: " + reason);
			}
			return new FxSyncResponse(null, currencies.size(), 0, 0, "실패: " + reason, OffsetDateTime.ofInstant(clock.instant(), SEOUL_ZONE));
		}
	}

	private FxLookup fetchSingleDayFxRates(LocalDate date) {
		return new FxLookup(date, keximFxClient.fetchRates(date));
	}

	/** On manual sync (weekends or before 11:00 KST), walk back up to 5 business days to find the latest published rate. */
	private FxLookup fetchLatestFxRates(LocalDate startDate) {
		LocalDate cursor = clampToWeekday(startDate);
		for (int step = 0; step < KEXIM_LOOKBACK_DAYS; step++) {
			Map<String, BigDecimal> rates = keximFxClient.fetchRates(cursor);
			if (!rates.isEmpty()) {
				return new FxLookup(cursor, rates);
			}
			cursor = previousWeekday(cursor);
		}
		return new FxLookup(startDate, Map.of());
	}

	private boolean readyForSchedule(String source, boolean configured) {
		if (configured) {
			return true;
		}
		if (warnedUnconfigured.add(source)) {
			log.info("{} API key is not configured; collection skipped (manual input still works).", source);
		}
		integrationStatus.record(source, false, "키 미설정: 수집 건너뜀");
		return false;
	}

	private void pause() {
		if (callIntervalMillis <= 0) {
			return;
		}
		try {
			Thread.sleep(callIntervalMillis);
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
		}
	}

	static TradingSession domesticSession(Instant instant) {
		ZonedDateTime seoul = instant.atZone(SEOUL_ZONE);
		DayOfWeek day = seoul.getDayOfWeek();
		if (day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY) {
			return new TradingSession(clampToWeekday(seoul.toLocalDate()), true);
		}
		boolean finalized = !seoul.toLocalTime().isBefore(KRX_CLOSE);
		return new TradingSession(seoul.toLocalDate(), finalized);
	}

	static TradingSession usSession(Instant instant) {
		ZonedDateTime ny = instant.atZone(NEW_YORK_ZONE);
		DayOfWeek day = ny.getDayOfWeek();
		if (day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY) {
			return new TradingSession(clampToWeekday(ny.toLocalDate()), true);
		}
		LocalTime time = ny.toLocalTime();
		if (time.isBefore(US_OPEN)) {
			return new TradingSession(previousWeekday(ny.toLocalDate()), true);
		}
		boolean finalized = !time.isBefore(US_CLOSE);
		return new TradingSession(ny.toLocalDate(), finalized);
	}

	private static LocalDate clampToWeekday(LocalDate date) {
		return switch (date.getDayOfWeek()) {
			case SATURDAY -> date.minusDays(1);
			case SUNDAY -> date.minusDays(2);
			default -> date;
		};
	}

	private static LocalDate previousWeekday(LocalDate date) {
		return switch (date.getDayOfWeek()) {
			case MONDAY -> date.minusDays(3);
			case SUNDAY -> date.minusDays(2);
			default -> date.minusDays(1);
		};
	}

	record TradingSession(LocalDate tradingDate, boolean finalized) {
	}

	private record FxLookup(LocalDate date, Map<String, BigDecimal> rates) {
	}
}
