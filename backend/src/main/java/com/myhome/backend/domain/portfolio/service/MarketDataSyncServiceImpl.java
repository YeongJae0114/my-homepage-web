package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.client.IntegrationStatus;
import com.myhome.backend.domain.portfolio.client.KeximFxClient;
import com.myhome.backend.domain.portfolio.client.KisClient;
import com.myhome.backend.domain.portfolio.client.KisClient.KisDailyPrice;
import com.myhome.backend.domain.portfolio.client.KisClient.KisQuote;
import com.myhome.backend.domain.portfolio.client.TossInvestClient;
import com.myhome.backend.domain.portfolio.config.PortfolioProperties;
import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.FxSyncResponse;
import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.PriceBackfillResponse;
import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.PriceSyncResponse;
import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.PriceSyncScope;
import com.myhome.backend.domain.portfolio.dto.MarketDataDtos.SyncFailure;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.entity.MarketDataSource;
import com.myhome.backend.domain.portfolio.service.AlertService.QuotedInstrument;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;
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
	private static final LocalTime KRX_OPEN = LocalTime.of(9, 0);
	private static final LocalTime KRX_CLOSE = LocalTime.of(15, 30);
	private static final LocalTime US_OPEN = LocalTime.of(9, 30);
	private static final LocalTime US_CLOSE = LocalTime.of(16, 0);
	private static final int KEXIM_LOOKBACK_DAYS = 5;
	private static final int AUTO_BACKFILL_LOOKBACK_DAYS = 14;
	private static final int MIN_BACKFILL_DAYS = 1;
	private static final int MAX_BACKFILL_DAYS = 90;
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
	private StockEventNotifier stockEventNotifier;
	private TossInvestClient tossClient;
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

	/** Optional: collection works without it. */
	@Autowired(required = false)
	void setStockEventNotifier(StockEventNotifier stockEventNotifier) {
		this.stockEventNotifier = stockEventNotifier;
	}

	/** Optional: knows the one-off public holidays that PortfolioMarketCalendar does not list. */
	@Autowired(required = false)
	void setTossClient(TossInvestClient tossClient) {
		this.tossClient = tossClient;
	}

	/** On an unlisted holiday the price server repeats the last close, which must not become a flat day of its own. */
	private TradingSession krSession(Instant instant) {
		TradingSession session = domesticSession(instant);
		LocalDate last = tossClient == null ? null : tossClient.krLastBusinessDay(session.tradingDate());
		return last == null || !last.isBefore(session.tradingDate()) ? session : new TradingSession(last, true);
	}

	@EventListener(ApplicationReadyEvent.class)
	void scheduleStartupBackfill() {
		if (!kisClient.isConfigured()) {
			return;
		}
		Thread worker = new Thread(() -> {
			try {
				backfillMissingPricesScheduled();
			} catch (RuntimeException exception) {
				log.warn("Startup KIS price backfill failed: {}", exception.getMessage());
			}
		}, "portfolio-price-backfill-startup");
		worker.setDaemon(true);
		worker.start();
	}

	/** In the background: saving a trade must not wait for the price server. */
	@TransactionalEventListener
	void onHoldingRecorded(HoldingRecorded event) {
		if (!kisClient.isConfigured()) {
			return;
		}
		Thread worker = new Thread(() -> priceNewHolding(event.instrumentId()), "portfolio-price-new-holding");
		worker.setDaemon(true);
		worker.start();
	}

	/** One at a time, so that an import of many stocks stays within the call limit. */
	synchronized void priceNewHolding(Long instrumentId) {
		Instrument instrument = Stream.of(true, false)
				.flatMap(domestic -> marketDataService.collectionTargets(domestic).stream())
				.filter(target -> target.getId().equals(instrumentId))
				.findFirst().orElse(null);
		if (instrument == null) {
			return;
		}
		boolean domestic = instrument.getMarket() == Market.KRX;
		try {
			KisQuote quote = domestic
					? kisClient.fetchDomesticQuote(instrument.getSymbol())
					: kisClient.fetchOverseasQuote(instrument.getMarket(), instrument.getSymbol());
			TradingSession session = domestic ? krSession(clock.instant()) : usSession(clock.instant());
			marketDataService.recordCollectedPrice(instrumentId, session.tradingDate(), quote.price(), session.finalized(), false);
		} catch (RuntimeException exception) {
			log.warn("First price failed for {}: {}", instrument.getSymbol(), exception.getMessage());
		}
		if (instrument.isForeignCurrency()) {
			try {
				syncFxRatesOnDemand(false);
			} catch (RuntimeException exception) {
				log.warn("Exchange rate failed for new holding {}: {}", instrument.getSymbol(), exception.getMessage());
			}
		}
		pause();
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
	public PriceBackfillResponse backfillPricesOnDemand(int lookbackDays) {
		if (!kisClient.isConfigured()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "KIS API 키가 설정되지 않았습니다");
		}
		if (!priceSyncing.compareAndSet(false, true)) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "시세 동기화 또는 복구가 이미 진행 중입니다. 잠시 후 다시 시도하세요.");
		}
		int days = Math.max(MIN_BACKFILL_DAYS, Math.min(MAX_BACKFILL_DAYS, lookbackDays));
		try {
			return runPriceBackfill(days, true, clock.instant());
		} finally {
			priceSyncing.set(false);
		}
	}

	@Override
	public void backfillMissingPricesScheduled() {
		if (!readyForSchedule(IntegrationStatus.KIS, kisClient.isConfigured())) {
			return;
		}
		if (!priceSyncing.compareAndSet(false, true)) {
			log.info("Skipping scheduled KIS price backfill: another sync is already running.");
			return;
		}
		try {
			runPriceBackfill(AUTO_BACKFILL_LOOKBACK_DAYS, false, clock.instant());
		} finally {
			priceSyncing.set(false);
		}
	}

	@Override
	public FxSyncResponse syncFxRatesOnDemand(boolean force) {
		if (!fxConfigured()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "환율을 가져올 API 키가 설정되지 않았습니다");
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
		if (market == Market.KRX && krSession(now.toInstant()).tradingDate().isBefore(now.toLocalDate())) {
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
		if (!readyForSchedule(IntegrationStatus.KEXIM, fxConfigured())) {
			return;
		}
		if (!fxSyncing.compareAndSet(false, true)) {
			log.info("Skipping scheduled exchange rate collection: another sync is already running.");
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
		TradingSession krSession = scope == PriceSyncScope.US ? domesticSession(referenceTime) : krSession(referenceTime);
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

		if (stockEventNotifier != null && !collectedQuotes.isEmpty()) {
			try {
				stockEventNotifier.checkSharpMoves(collectedQuotes);
			} catch (RuntimeException exception) {
				log.warn("Sharp move check failed after KIS sync: {}", exception.getMessage());
			}
		}

		// Owner-triggered syncs show their failures on screen; only the scheduled ones fail unseen.
		if (alertService != null && !manualTrigger && !targets.isEmpty()) {
			try {
				alertService.trackCollection(scope == PriceSyncScope.KR ? "국내" : "미국", collectedQuotes.isEmpty(),
						failures.isEmpty() ? null : failures.get(0).reason());
			} catch (RuntimeException exception) {
				log.warn("Collection outage notice failed: {}", exception.getMessage());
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

	private PriceBackfillResponse runPriceBackfill(int lookbackDays, boolean manualTrigger, Instant referenceTime) {
		Instant deadline = manualTrigger ? clock.instant().plus(properties.effectiveSyncDeadline()) : Instant.MAX;
		List<Instrument> targets = new ArrayList<>();
		targets.addAll(marketDataService.collectionTargets(true));
		targets.addAll(marketDataService.collectionTargets(false));

		LocalDate earliestTxDate = manualTrigger ? null : marketDataService.earliestTransactionDate();
		int backfilledInstruments = 0;
		int savedRows = 0;
		int skippedExisting = 0;
		List<SyncFailure> failures = new ArrayList<>();
		boolean timedOut = false;
		boolean madeApiCall = false;

		for (Instrument instrument : targets) {
			if (manualTrigger && !clock.instant().isBefore(deadline)) {
				timedOut = true;
				break;
			}
			Market market = instrument.getMarket();
			LocalDate toDate = latestClosedTradingDay(market, referenceTime);
			LocalDate fromDate = toDate.minusDays(lookbackDays - 1L);
			if (earliestTxDate != null && earliestTxDate.isAfter(fromDate)) {
				fromDate = earliestTxDate;
			}
			if (fromDate.isAfter(toDate)) {
				continue;
			}

			Set<LocalDate> existingDates = marketDataService.finalizedPriceDatesBetween(instrument.getId(), fromDate, toDate);
			NavigableSet<LocalDate> missingDates = missingTradingDays(market, fromDate, toDate, existingDates);
			if (missingDates.isEmpty()) {
				skippedExisting += existingDates.size();
				continue;
			}

			if (madeApiCall) {
				pause();
			}
			madeApiCall = true;
			try {
				LocalDate fetchFrom = missingDates.first();
				LocalDate fetchTo = missingDates.last();
				List<KisDailyPrice> candles = market == Market.KRX
						? kisClient.fetchDomesticDailyPrices(instrument.getSymbol(), fetchFrom, fetchTo)
						: kisClient.fetchOverseasDailyPrices(market, instrument.getSymbol(), fetchFrom, fetchTo);
				int savedForInstrument = 0;
				for (KisDailyPrice candle : candles) {
					LocalDate date = candle.date();
					if (date.isAfter(toDate) || !PortfolioMarketCalendar.isTradingDay(market, date)) {
						continue;
					}
					if (existingDates.contains(date)) {
						skippedExisting++;
						continue;
					}
					if (marketDataService.recordCollectedPrice(instrument.getId(), date, candle.closePrice(), true, false)) {
						savedRows++;
						savedForInstrument++;
					} else {
						skippedExisting++;
					}
				}
				if (savedForInstrument > 0) {
					backfilledInstruments++;
				}
			} catch (RuntimeException exception) {
				String reason = exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
				failures.add(new SyncFailure(instrument.getId(), instrument.getSymbol(), instrument.getName(), reason));
				log.warn("KIS daily backfill failed for {}: {}", instrument.getSymbol(), reason);
			}
		}

		if (manualTrigger || savedRows > 0 || !failures.isEmpty()) {
			String summary = "백필 %d일: %d/%d종목 보충 · %d건 저장 · 실패 %d%s".formatted(
					lookbackDays, backfilledInstruments, targets.size(), savedRows, failures.size(),
					timedOut ? " (시간 제한으로 일부 중단)" : "");
			integrationStatus.record(IntegrationStatus.KIS, true, summary);
			log.info("KIS backfill: {}", summary);
		} else {
			log.debug("KIS scheduled backfill: all {} held instruments up to date.", targets.size());
		}

		return new PriceBackfillResponse(
				lookbackDays,
				targets.size(),
				backfilledInstruments,
				savedRows,
				skippedExisting,
				failures.size(),
				timedOut,
				failures,
				OffsetDateTime.ofInstant(clock.instant(), SEOUL_ZONE));
	}

	private static NavigableSet<LocalDate> missingTradingDays(
			Market market, LocalDate from, LocalDate to, Set<LocalDate> existingDates) {
		NavigableSet<LocalDate> missing = new TreeSet<>();
		for (LocalDate cursor = from; !cursor.isAfter(to); cursor = cursor.plusDays(1)) {
			if (PortfolioMarketCalendar.isTradingDay(market, cursor) && !existingDates.contains(cursor)) {
				missing.add(cursor);
			}
		}
		return missing;
	}

	static LocalDate latestClosedTradingDay(Market market, Instant referenceTime) {
		TradingSession session = market == Market.KRX ? domesticSession(referenceTime) : usSession(referenceTime);
		if (session.finalized()) {
			return session.tradingDate();
		}
		return PortfolioMarketCalendar.previousTradingDay(market, session.tradingDate());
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
			FxLookup lookup = fetchLiveFxRate(currencies, today);
			if (lookup == null) {
				lookup = manualTrigger ? fetchLatestFxRates(today) : fetchSingleDayFxRates(today);
			}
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
				if (marketDataService.recordCollectedFx(currency, lookup.date(), rate, lookup.source(), force)) {
					saved++;
				} else {
					skippedManual++;
				}
			}
			String message = "환율 %s: %d/%d 저장%s".formatted(
					lookup.date(), saved, currencies.size(),
					skippedManual > 0 ? " (수동값 유지 " + skippedManual + ")" : "");
			integrationStatus.record(IntegrationStatus.KEXIM, true, message);
			log.info("Exchange rate collection: {}", message);
			return new FxSyncResponse(
					lookup.date(), currencies.size(), saved, skippedManual, message,
					OffsetDateTime.ofInstant(clock.instant(), SEOUL_ZONE));
		} catch (RuntimeException exception) {
			String reason = exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
			integrationStatus.record(IntegrationStatus.KEXIM, true, "실패: " + reason);
			log.warn("Exchange rate collection failed: {}", reason);
			if (manualTrigger) {
				throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "환율 조회에 실패했습니다: " + reason);
			}
			return new FxSyncResponse(null, currencies.size(), 0, 0, "실패: " + reason, OffsetDateTime.ofInstant(clock.instant(), SEOUL_ZONE));
		}
	}

	private boolean fxConfigured() {
		return kisClient.isConfigured() || keximFxClient.isConfigured();
	}

	/** The market rate right now. Null when it is unavailable, so that the daily Eximbank rate is used instead. */
	private FxLookup fetchLiveFxRate(Set<String> currencies, LocalDate today) {
		if (!kisClient.isConfigured() || !currencies.equals(Set.of("USD"))) {
			return null;
		}
		try {
			KisQuote quote = kisClient.fetchWonPerDollar();
			if (quote != null && quote.price() != null && quote.price().signum() > 0) {
				return new FxLookup(today, Map.of("USD", quote.price()), MarketDataSource.KIS);
			}
		} catch (RuntimeException exception) {
			if (!keximFxClient.isConfigured()) {
				throw exception;
			}
			log.warn("Live exchange rate failed, using Eximbank: {}", exception.getMessage());
		}
		return null;
	}

	private FxLookup fetchSingleDayFxRates(LocalDate date) {
		return new FxLookup(date, keximFxClient.fetchRates(date), MarketDataSource.KEXIM);
	}

	/** On manual sync (weekends, KRX holidays, or before 11:00 KST), walk back up to 5 business days to find the latest published rate. */
	private FxLookup fetchLatestFxRates(LocalDate startDate) {
		LocalDate cursor = PortfolioMarketCalendar.clampToTradingDay(Market.KRX, startDate);
		for (int step = 0; step < KEXIM_LOOKBACK_DAYS; step++) {
			Map<String, BigDecimal> rates = keximFxClient.fetchRates(cursor);
			if (!rates.isEmpty()) {
				return new FxLookup(cursor, rates, MarketDataSource.KEXIM);
			}
			cursor = PortfolioMarketCalendar.previousTradingDay(Market.KRX, cursor);
		}
		return new FxLookup(startDate, Map.of(), MarketDataSource.KEXIM);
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
		LocalDate date = seoul.toLocalDate();
		if (!PortfolioMarketCalendar.isTradingDay(Market.KRX, date)) {
			return new TradingSession(PortfolioMarketCalendar.clampToTradingDay(Market.KRX, date), true);
		}
		LocalTime time = seoul.toLocalTime();
		if (time.isBefore(KRX_OPEN)) {
			return new TradingSession(PortfolioMarketCalendar.previousTradingDay(Market.KRX, date), true);
		}
		boolean finalized = !time.isBefore(KRX_CLOSE);
		return new TradingSession(date, finalized);
	}

	static TradingSession usSession(Instant instant) {
		ZonedDateTime ny = instant.atZone(NEW_YORK_ZONE);
		LocalDate date = ny.toLocalDate();
		if (!PortfolioMarketCalendar.isTradingDay(Market.NASDAQ, date)) {
			return new TradingSession(PortfolioMarketCalendar.clampToTradingDay(Market.NASDAQ, date), true);
		}
		LocalTime time = ny.toLocalTime();
		if (time.isBefore(US_OPEN)) {
			return new TradingSession(PortfolioMarketCalendar.previousTradingDay(Market.NASDAQ, date), true);
		}
		boolean finalized = !time.isBefore(US_CLOSE);
		return new TradingSession(date, finalized);
	}

	record TradingSession(LocalDate tradingDate, boolean finalized) {
	}

	private record FxLookup(LocalDate date, Map<String, BigDecimal> rates, MarketDataSource source) {
	}
}
