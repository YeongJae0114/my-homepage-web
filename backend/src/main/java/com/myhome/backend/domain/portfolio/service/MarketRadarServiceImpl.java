package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.client.KisClient;
import com.myhome.backend.domain.portfolio.client.KisClient.KisDailyPrice;
import com.myhome.backend.domain.portfolio.client.KisClient.KisQuote;
import com.myhome.backend.domain.portfolio.client.KisClient.KisRankedStock;
import com.myhome.backend.domain.portfolio.dto.MarketRadarDtos.MarketRadarResponse;
import com.myhome.backend.domain.portfolio.dto.MarketRadarDtos.QuickWatchRequest;
import com.myhome.backend.domain.portfolio.dto.MarketRadarDtos.RadarQuoteItem;
import com.myhome.backend.domain.portfolio.dto.MarketRadarDtos.WatchlistItem;
import com.myhome.backend.domain.portfolio.dto.PortfolioNumbers;
import com.myhome.backend.domain.portfolio.entity.AlertRule;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.Instrument.AssetClass;
import com.myhome.backend.domain.portfolio.entity.Instrument.InstrumentType;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.entity.Instrument.PriceSource;
import com.myhome.backend.domain.portfolio.entity.Instrument.Region;
import com.myhome.backend.domain.portfolio.entity.Instrument.TaxType;
import com.myhome.backend.domain.portfolio.entity.Price;
import com.myhome.backend.domain.portfolio.repository.AlertRuleRepository;
import com.myhome.backend.domain.portfolio.repository.InstrumentRepository;
import com.myhome.backend.domain.portfolio.repository.LedgerTransactionRepository;
import com.myhome.backend.domain.portfolio.repository.PriceRepository;
import com.myhome.backend.domain.portfolio.service.MarketDataSyncServiceImpl.TradingSession;
import jakarta.annotation.PreDestroy;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Provides non-held US & KR market visibility across three layers:
 * 1) Owner Watchlist (DB-backed, synced by KIS)
 * 2) Option A: Curated US/KR benchmarks + 6 sector leaders each
 * 3) Option B: Live KIS top-traded (거래대금 상위) individual leaders with penny/ETF/SPAC noise filtering.
 * External KIS radar snapshots are cached in memory for 10 minutes to protect KIS rate limits.
 */
@Slf4j
@Service
public class MarketRadarServiceImpl implements MarketRadarService {

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	private static final Duration RADAR_CACHE_TTL = Duration.ofMinutes(10);
	private static final int TOP_TRADED_LIMIT = 5;
	private static final int MAX_WATCHLIST_SIZE = 30;
	private static final int WATCHLIST_PRICE_WINDOW_DAYS = 30;
	private static final int QUICK_ADD_BACKFILL_DAYS = 60;
	private static final long DEFAULT_CALL_INTERVAL_MS = 220L;

	public enum SpecKind {
		STOCK_OR_ETF,
		OVERSEAS_INDEX,
		DOMESTIC_INDEX
	}

	public record RadarSpec(String symbol, String name, String sector, Market market, SpecKind kind) {
		public RadarSpec(String symbol, String name, String sector, Market market) {
			this(symbol, name, sector, market, SpecKind.STOCK_OR_ETF);
		}
	}

	public static final List<RadarSpec> US_BENCHMARKS = List.of(
			new RadarSpec("SPX", "미국 S&P500", "지수", Market.NYSE, SpecKind.OVERSEAS_INDEX),
			new RadarSpec("COMP", "미국 나스닥", "지수", Market.NASDAQ, SpecKind.OVERSEAS_INDEX),
			new RadarSpec(".DJI", "미국 다우존스", "지수", Market.NYSE, SpecKind.OVERSEAS_INDEX),
			new RadarSpec("SOXX", "미국 반도체", "반도체", Market.NASDAQ),
			new RadarSpec("TLT", "미국 장기국채", "채권", Market.NASDAQ));

	public static final List<RadarSpec> US_SECTOR_LEADERS = List.of(
			new RadarSpec("NVDA", "엔비디아", "AI 반도체", Market.NASDAQ),
			new RadarSpec("AAPL", "애플", "빅테크", Market.NASDAQ),
			new RadarSpec("MSFT", "마이크로소프트", "클라우드·AI", Market.NASDAQ),
			new RadarSpec("TSLA", "테슬라", "전기차·로봇", Market.NASDAQ),
			new RadarSpec("AMZN", "아마존", "소비·클라우드", Market.NASDAQ),
			new RadarSpec("GLD", "금 현물(GLD)", "안전자산", Market.AMEX));

	public static final List<RadarSpec> KR_BENCHMARKS = List.of(
			new RadarSpec("0001", "코스피", "지수", Market.KRX, SpecKind.DOMESTIC_INDEX),
			new RadarSpec("1001", "코스닥", "지수", Market.KRX, SpecKind.DOMESTIC_INDEX));

	public static final List<RadarSpec> KR_SECTOR_LEADERS = List.of(
			new RadarSpec("005930", "삼성전자", "반도체", Market.KRX),
			new RadarSpec("000660", "SK하이닉스", "AI 메모리", Market.KRX),
			new RadarSpec("373220", "LG에너지솔루션", "2차전지", Market.KRX),
			new RadarSpec("035420", "NAVER", "인터넷·AI", Market.KRX),
			new RadarSpec("207940", "삼성바이오로직스", "바이오", Market.KRX),
			new RadarSpec("012450", "한화에어로스페이스", "방산·우주", Market.KRX));

	private final KisClient kisClient;
	private final InstrumentRepository instrumentRepository;
	private final PriceRepository priceRepository;
	private final LedgerTransactionRepository transactionRepository;
	private final AlertRuleRepository alertRuleRepository;
	private final MarketDataService marketDataService;
	private final Clock clock;
	private final long callIntervalMs;
	private final boolean asyncRefreshEnabled;
	private final AtomicBoolean backgroundRefreshing = new AtomicBoolean(false);
	private final ExecutorService radarExecutor = Executors.newSingleThreadExecutor(runnable -> {
		Thread thread = new Thread(runnable, "portfolio-market-radar");
		thread.setDaemon(true);
		return thread;
	});
	private volatile CachedExternalRadar cachedRadar;

	@Autowired
	public MarketRadarServiceImpl(
			KisClient kisClient,
			InstrumentRepository instrumentRepository,
			PriceRepository priceRepository,
			LedgerTransactionRepository transactionRepository,
			AlertRuleRepository alertRuleRepository,
			MarketDataService marketDataService
	) {
		this(kisClient, instrumentRepository, priceRepository, transactionRepository, alertRuleRepository,
				marketDataService, Clock.systemUTC(), DEFAULT_CALL_INTERVAL_MS, true);
	}

	MarketRadarServiceImpl(
			KisClient kisClient,
			InstrumentRepository instrumentRepository,
			PriceRepository priceRepository,
			LedgerTransactionRepository transactionRepository,
			AlertRuleRepository alertRuleRepository,
			MarketDataService marketDataService,
			Clock clock,
			long callIntervalMs
	) {
		this(kisClient, instrumentRepository, priceRepository, transactionRepository, alertRuleRepository,
				marketDataService, clock, callIntervalMs, false);
	}

	MarketRadarServiceImpl(
			KisClient kisClient,
			InstrumentRepository instrumentRepository,
			PriceRepository priceRepository,
			LedgerTransactionRepository transactionRepository,
			AlertRuleRepository alertRuleRepository,
			MarketDataService marketDataService,
			Clock clock,
			long callIntervalMs,
			boolean asyncRefreshEnabled
	) {
		this.kisClient = kisClient;
		this.instrumentRepository = instrumentRepository;
		this.priceRepository = priceRepository;
		this.transactionRepository = transactionRepository;
		this.alertRuleRepository = alertRuleRepository;
		this.marketDataService = marketDataService;
		this.clock = clock;
		this.callIntervalMs = callIntervalMs;
		this.asyncRefreshEnabled = asyncRefreshEnabled;
	}

	@EventListener(ApplicationReadyEvent.class)
	void warmOnStartup() {
		if (asyncRefreshEnabled && kisClient.isConfigured()) {
			warmMarketRadarAsync();
		}
	}

	@PreDestroy
	void shutdown() {
		radarExecutor.shutdownNow();
	}

	@Override
	public void warmMarketRadarAsync() {
		if (!kisClient.isConfigured()) {
			return;
		}
		if (!asyncRefreshEnabled) {
			refreshSynchronously(clock.instant(), true);
			return;
		}
		triggerBackgroundRefresh(clock.instant());
	}

	@Override
	public MarketRadarResponse getMarketRadar(boolean forceRefresh) {
		Instant now = clock.instant();
		CachedExternalRadar external = loadOrRefreshExternalRadar(forceRefresh, now);
		OwnerState ownerState = loadOwnerState();

		return new MarketRadarResponse(
				kisClient.isConfigured(),
				enrichItems(external.usBenchmarks(), ownerState),
				enrichItems(external.usSectorLeaders(), ownerState),
				enrichItems(external.usTopTraded(), ownerState),
				enrichItems(external.krBenchmarks(), ownerState),
				enrichItems(external.krSectorLeaders(), ownerState),
				enrichItems(external.krTopTraded(), ownerState),
				buildWatchlist(ownerState),
				OffsetDateTime.ofInstant(external.fetchedAt(), SEOUL));
	}

	@Override
	@Transactional(readOnly = true)
	public List<WatchlistItem> getWatchlist() {
		return buildWatchlist(loadOwnerState());
	}

	@Override
	public WatchlistItem quickAddWatch(QuickWatchRequest request) {
		String cleanSymbol = request.symbol().trim().toUpperCase(Locale.ROOT);
		String cleanName = request.name().trim();
		String cleanMemo = request.watchMemo() == null || request.watchMemo().isBlank() ? null : request.watchMemo().trim();
		Market market = request.market();

		Instrument instrument = instrumentRepository.findByMarketAndSymbol(market, cleanSymbol).orElse(null);
		if (instrument != null && !instrument.isActive()) {
			throw new LedgerValidationException("비활성 종목입니다. 종목 설정에서 활성화해 주세요.");
		}
		if (instrument == null || !instrument.isWatched()) {
			long currentWatched = instrumentRepository.findByWatchedTrueAndActiveTrueOrderByMarketAscNameAsc().size();
			if (currentWatched >= MAX_WATCHLIST_SIZE) {
				throw new LedgerValidationException("관심 종목은 최대 %d개까지 등록할 수 있습니다.".formatted(MAX_WATCHLIST_SIZE));
			}
		}
		if (instrument == null) {
			InstrumentType type = request.instrumentType() == null ? InstrumentType.STOCK : request.instrumentType();
			Region region = market == Market.KRX ? Region.KR : Region.US;
			TaxType taxType = market != Market.KRX
					? TaxType.FOREIGN_STOCK
					: (type == InstrumentType.STOCK ? TaxType.DOMESTIC_STOCK : TaxType.DOMESTIC_EQUITY_ETF);
			instrument = instrumentRepository.save(Instrument.builder()
					.symbol(cleanSymbol)
					.name(cleanName)
					.market(market)
					.tradingCurrency(market == Market.KRX ? "KRW" : "USD")
					.instrumentType(type)
					.underlyingAssetClass(request.underlyingAssetClass() == null ? AssetClass.EQUITY : request.underlyingAssetClass())
					.exposureRegion(request.exposureRegion() == null ? region : request.exposureRegion())
					.fxHedged(Boolean.TRUE.equals(request.fxHedged()))
					.taxType(request.taxType() == null ? taxType : request.taxType())
					.priceSource(PriceSource.KIS)
					.active(true)
					.watched(true)
					.watchMemo(cleanMemo)
					.build());
		} else {
			instrument.updateWatch(true, cleanMemo != null ? cleanMemo : instrument.getWatchMemo());
			instrument = instrumentRepository.save(instrument);
		}

		// Best-effort immediate KIS quote + 60-day daily candle backfill so newly watched stocks show
		// daily change % and full candle/MA charts immediately without waiting for the 17:45 backfill job.
		BigDecimal liveDailyChangePct = null;
		if (kisClient.isConfigured()) {
			Instant now = clock.instant();
			boolean domestic = market == Market.KRX;
			boolean fetchedQuote = false;
			try {
				KisQuote quote = domestic
						? kisClient.fetchDomesticQuote(cleanSymbol)
						: kisClient.fetchOverseasQuote(market, cleanSymbol);
				fetchedQuote = true;
				if (quote != null && quote.price() != null) {
					liveDailyChangePct = quote.dailyChangePct();
					TradingSession session = domestic
							? MarketDataSyncServiceImpl.domesticSession(now)
							: MarketDataSyncServiceImpl.usSession(now);
					marketDataService.recordCollectedPrice(
							instrument.getId(), session.tradingDate(), quote.price(), session.finalized(), false);
				}
			} catch (RuntimeException exception) {
				log.debug("Initial quote fetch skipped on quickAddWatch for {}: {}", cleanSymbol, exception.getMessage());
			}
			backfillNewWatchlistHistory(instrument, now, fetchedQuote);
		}

		Long savedId = instrument.getId();
		WatchlistItem item = buildWatchlist(loadOwnerState()).stream()
				.filter(w -> w.instrumentId().equals(savedId))
				.findFirst()
				.orElseThrow();
		if (item.dailyChangePct() == null && liveDailyChangePct != null) {
			return new WatchlistItem(
					item.instrumentId(),
					item.symbol(),
					item.name(),
					item.market(),
					item.tradingCurrency(),
					item.closePrice(),
					PortfolioNumbers.percent(liveDailyChangePct),
					item.priceDate(),
					item.held(),
					item.watchMemo(),
					item.activeAlertCount());
		}
		return item;
	}

	private void backfillNewWatchlistHistory(Instrument instrument, Instant now, boolean pauseBeforeCall) {
		Market market = instrument.getMarket();
		LocalDate toDate = MarketDataSyncServiceImpl.latestClosedTradingDay(market, now);
		LocalDate fromDate = toDate.minusDays(QUICK_ADD_BACKFILL_DAYS - 1L);
		Set<LocalDate> existingDates = marketDataService.finalizedPriceDatesBetween(instrument.getId(), fromDate, toDate);
		if (existingDates.size() >= 2) {
			return;
		}
		if (pauseBeforeCall) {
			pause();
		}
		try {
			List<KisDailyPrice> candles = market == Market.KRX
					? kisClient.fetchDomesticDailyPrices(instrument.getSymbol(), fromDate, toDate)
					: kisClient.fetchOverseasDailyPrices(market, instrument.getSymbol(), fromDate, toDate);
			if (candles == null) {
				return;
			}
			for (KisDailyPrice candle : candles) {
				LocalDate date = candle.date();
				if (date == null || candle.closePrice() == null
						|| date.isAfter(toDate)
						|| !PortfolioMarketCalendar.isTradingDay(market, date)
						|| existingDates.contains(date)) {
					continue;
				}
				marketDataService.recordCollectedPrice(instrument.getId(), date, candle.closePrice(), true, false);
			}
		} catch (RuntimeException exception) {
			log.debug("Immediate candle backfill skipped on quickAddWatch for {}: {}",
					instrument.getSymbol(), exception.getMessage());
		}
	}

	private CachedExternalRadar loadOrRefreshExternalRadar(boolean forceRefresh, Instant now) {
		if (!kisClient.isConfigured()) {
			return new CachedExternalRadar(List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), now, now);
		}
		CachedExternalRadar current = cachedRadar;
		if (!forceRefresh && current != null) {
			if (now.isBefore(current.expiresAt())) {
				return current;
			}
			// Stale-While-Revalidate: serve the last radar snapshot immediately and refresh in background.
			if (asyncRefreshEnabled) {
				triggerBackgroundRefresh(now);
				return current;
			}
		}
		return refreshSynchronously(now, forceRefresh);
	}

	private void triggerBackgroundRefresh(Instant requestedAt) {
		if (!backgroundRefreshing.compareAndSet(false, true)) {
			return;
		}
		radarExecutor.submit(() -> {
			try {
				refreshSynchronously(clock.instant(), true);
			} catch (RuntimeException exception) {
				log.debug("Background market radar refresh failed (requestedAt={}): {}", requestedAt, exception.getMessage());
			} finally {
				backgroundRefreshing.set(false);
			}
		});
	}

	private synchronized CachedExternalRadar refreshSynchronously(Instant now, boolean forceRefresh) {
		CachedExternalRadar current = cachedRadar;
		if (!forceRefresh && current != null && now.isBefore(current.expiresAt())) {
			return current;
		}
		if (!kisClient.isConfigured()) {
			return new CachedExternalRadar(List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), now, now);
		}

		List<RawRadarItem> usBench = fetchSpecs(US_BENCHMARKS, false);
		List<RawRadarItem> usSectors = fetchSpecs(US_SECTOR_LEADERS, true);
		List<RawRadarItem> usTop = fetchUsTopTraded();
		List<RawRadarItem> krBench = fetchSpecs(KR_BENCHMARKS, true);
		List<RawRadarItem> krSectors = fetchSpecs(KR_SECTOR_LEADERS, true);
		List<RawRadarItem> krTop = fetchKrTopTraded();

		Instant completedAt = clock.instant();
		CachedExternalRadar refreshed = new CachedExternalRadar(
				usBench, usSectors, usTop, krBench, krSectors, krTop, completedAt, completedAt.plus(RADAR_CACHE_TTL));
		cachedRadar = refreshed;
		return refreshed;
	}

	private List<RawRadarItem> fetchSpecs(List<RadarSpec> specs, boolean pauseBeforeFirst) {
		List<RawRadarItem> items = new ArrayList<>(specs.size());
		for (int i = 0; i < specs.size(); i++) {
			if (pauseBeforeFirst || i > 0) {
				pause();
			}
			RadarSpec spec = specs.get(i);
			try {
				KisQuote q = switch (spec.kind()) {
					case OVERSEAS_INDEX -> kisClient.fetchOverseasIndex(spec.symbol());
					case DOMESTIC_INDEX -> kisClient.fetchDomesticIndex(spec.symbol());
					case STOCK_OR_ETF -> spec.market() == Market.KRX
							? kisClient.fetchDomesticQuote(spec.symbol())
							: kisClient.fetchOverseasQuote(spec.market(), spec.symbol());
				};
				if (q != null && q.price() != null) {
					String currency = spec.kind() == SpecKind.STOCK_OR_ETF
							? (spec.market() == Market.KRX ? "KRW" : "USD")
							: "PT";
					items.add(new RawRadarItem(
							spec.symbol(),
							spec.name(),
							spec.sector(),
							spec.market(),
							currency,
							q.price(),
							q.dailyChangePct(),
							null));
				}
			} catch (RuntimeException exception) {
				log.debug("Market radar quote skipped for {}: {}", spec.symbol(), exception.getMessage());
			}
		}
		return items;
	}

	private List<RawRadarItem> fetchKrTopTraded() {
		pause();
		try {
			List<KisRankedStock> ranked = kisClient.fetchDomesticTopTraded(TOP_TRADED_LIMIT);
			return ranked.stream()
					.map(r -> new RawRadarItem(
							r.symbol(), r.name(), "거래대금 상위", Market.KRX, "KRW",
							r.price(), r.dailyChangePct(), r.tradingValue()))
					.toList();
		} catch (RuntimeException exception) {
			log.debug("KR top-traded ranking unavailable (falling back to sector leaders only): {}", exception.getMessage());
			return List.of();
		}
	}

	private List<RawRadarItem> fetchUsTopTraded() {
		Map<String, KisRankedStock> merged = new LinkedHashMap<>();
		for (Market m : List.of(Market.NASDAQ, Market.NYSE)) {
			pause();
			try {
				for (KisRankedStock stock : kisClient.fetchOverseasTopTraded(m, TOP_TRADED_LIMIT)) {
					merged.putIfAbsent(stock.symbol(), stock);
				}
			} catch (RuntimeException exception) {
				log.debug("US top-traded ranking unavailable for {}: {}", m, exception.getMessage());
			}
		}
		return merged.values().stream()
				.sorted(Comparator.comparing(KisRankedStock::tradingValue, Comparator.nullsLast(Comparator.reverseOrder())))
				.limit(TOP_TRADED_LIMIT)
				.map(r -> new RawRadarItem(
						r.symbol(), r.name(), "거래대금 상위", r.market(), "USD",
						r.price(), r.dailyChangePct(), r.tradingValue()))
				.toList();
	}

	private OwnerState loadOwnerState() {
		List<Instrument> allInstruments = instrumentRepository.findAllByOrderByNameAsc();
		Map<String, Instrument> byMarketSymbol = new HashMap<>();
		for (Instrument inst : allInstruments) {
			byMarketSymbol.put(inst.getMarket().name() + ":" + inst.getSymbol().toUpperCase(Locale.ROOT), inst);
		}
		Set<Long> heldIds = new TreeSet<>();
		HoldingsCalculator.replay(transactionRepository.findAllByOrderByTradeDateAscIdAsc()).positions().values().stream()
				.filter(p -> p.quantity().signum() > 0)
				.forEach(p -> heldIds.add(p.instrumentId()));

		Map<Long, Integer> alertCounts = new HashMap<>();
		for (AlertRule rule : alertRuleRepository.findByEnabledTrueOrderByIdAsc()) {
			if (rule.getInstrumentId() != null) {
				alertCounts.merge(rule.getInstrumentId(), 1, Integer::sum);
			}
		}
		return new OwnerState(allInstruments, byMarketSymbol, heldIds, alertCounts);
	}

	private static List<RadarQuoteItem> enrichItems(List<RawRadarItem> raw, OwnerState state) {
		return raw.stream().map(item -> {
			Instrument match = state.byMarketSymbol().get(item.market().name() + ":" + item.symbol().toUpperCase(Locale.ROOT));
			// US top-traded might match across NASDAQ/NYSE/AMEX if registered under another US exchange
			if (match == null && item.market() != Market.KRX) {
				for (Market usMarket : List.of(Market.NASDAQ, Market.NYSE, Market.AMEX)) {
					match = state.byMarketSymbol().get(usMarket.name() + ":" + item.symbol().toUpperCase(Locale.ROOT));
					if (match != null) {
						break;
					}
				}
			}
			boolean held = match != null && state.heldIds().contains(match.getId());
			boolean watched = match != null && match.isWatched();
			return new RadarQuoteItem(
					item.symbol(),
					item.name(),
					item.sector(),
					item.market(),
					item.currency(),
					PortfolioNumbers.plain(item.price()),
					item.dailyChangePct() == null ? null : PortfolioNumbers.percent(item.dailyChangePct()),
					item.tradingValue() == null ? null : PortfolioNumbers.plain(item.tradingValue()),
					held,
					watched,
					match == null ? null : match.getId());
		}).toList();
	}

	private List<WatchlistItem> buildWatchlist(OwnerState state) {
		List<Instrument> watchedInstruments = state.allInstruments().stream()
				.filter(inst -> inst.isActive() && inst.isWatched())
				.toList();
		if (watchedInstruments.isEmpty()) {
			return List.of();
		}

		List<Long> watchedIds = watchedInstruments.stream().map(Instrument::getId).toList();
		LocalDate recentCutoff = LocalDate.ofInstant(clock.instant(), SEOUL).minusDays(WATCHLIST_PRICE_WINDOW_DAYS);
		Map<Long, List<Price>> latestTwoByInstrument = new HashMap<>();
		for (Price price : priceRepository.findByInstrumentIdInAndPriceDateGreaterThanEqualOrderByInstrumentIdAscPriceDateDesc(
				watchedIds, recentCutoff)) {
			List<Price> bucket = latestTwoByInstrument.computeIfAbsent(price.getInstrumentId(), k -> new ArrayList<>(2));
			if (bucket.size() < 2) {
				bucket.add(price);
			}
		}

		List<WatchlistItem> items = new ArrayList<>(watchedInstruments.size());
		for (Instrument inst : watchedInstruments) {
			List<Price> recentPrices = latestTwoByInstrument.get(inst.getId());
			if (recentPrices == null || recentPrices.size() < 2) {
				recentPrices = priceRepository.findTop2ByInstrumentIdOrderByPriceDateDesc(inst.getId());
			}
			BigDecimal latestClose = null;
			LocalDate latestDate = null;
			BigDecimal dailyChangePct = null;
			if (!recentPrices.isEmpty()) {
				Price latest = recentPrices.get(0);
				latestClose = PortfolioNumbers.plain(latest.getClosePrice());
				latestDate = latest.getPriceDate();
				if (recentPrices.size() >= 2) {
					BigDecimal prevClose = recentPrices.get(1).getClosePrice();
					if (prevClose != null && prevClose.signum() > 0) {
						dailyChangePct = PortfolioNumbers.percent(
								latest.getClosePrice().subtract(prevClose)
										.multiply(BigDecimal.valueOf(100))
										.divide(prevClose, 8, RoundingMode.HALF_UP));
					}
				}
			}
			items.add(new WatchlistItem(
					inst.getId(),
					inst.getSymbol(),
					inst.getName(),
					inst.getMarket(),
					inst.getTradingCurrency(),
					latestClose,
					dailyChangePct,
					latestDate,
					state.heldIds().contains(inst.getId()),
					inst.getWatchMemo(),
					state.alertCounts().getOrDefault(inst.getId(), 0)));
		}
		return items;
	}

	private void pause() {
		if (callIntervalMs <= 0) {
			return;
		}
		try {
			Thread.sleep(callIntervalMs);
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
		}
	}

	private record RawRadarItem(
			String symbol,
			String name,
			String sector,
			Market market,
			String currency,
			BigDecimal price,
			BigDecimal dailyChangePct,
			BigDecimal tradingValue
	) {
	}

	private record CachedExternalRadar(
			List<RawRadarItem> usBenchmarks,
			List<RawRadarItem> usSectorLeaders,
			List<RawRadarItem> usTopTraded,
			List<RawRadarItem> krBenchmarks,
			List<RawRadarItem> krSectorLeaders,
			List<RawRadarItem> krTopTraded,
			Instant fetchedAt,
			Instant expiresAt
	) {
	}

	private record OwnerState(
			List<Instrument> allInstruments,
			Map<String, Instrument> byMarketSymbol,
			Set<Long> heldIds,
			Map<Long, Integer> alertCounts
	) {
	}
}
