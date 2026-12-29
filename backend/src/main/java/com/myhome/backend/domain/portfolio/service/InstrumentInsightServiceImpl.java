package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.client.KisClient;
import com.myhome.backend.domain.portfolio.client.KisClient.KisDailyPrice;
import com.myhome.backend.domain.portfolio.client.KisClient.KisValuation;
import com.myhome.backend.domain.portfolio.client.TossInvestClient;
import com.myhome.backend.domain.portfolio.client.TossInvestClient.InvestorFlow;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.CandlePoint;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.InstrumentInsightResponse;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.MarketComparison;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.TradeRecord;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.Valuation;
import com.myhome.backend.domain.portfolio.dto.PortfolioNumbers;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.Instrument.AssetClass;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.entity.Instrument.Region;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction;
import com.myhome.backend.domain.portfolio.entity.LedgerTransaction.TransactionType;
import com.myhome.backend.domain.portfolio.entity.Price;
import com.myhome.backend.domain.portfolio.repository.InstrumentRepository;
import com.myhome.backend.domain.portfolio.repository.LedgerTransactionRepository;
import com.myhome.backend.domain.portfolio.repository.PriceRepository;
import com.myhome.backend.domain.portfolio.service.CandleMetricsCalculator.CandleMetrics;
import com.myhome.backend.domain.portfolio.service.CandleMetricsCalculator.DailyCandle;
import com.myhome.backend.domain.portfolio.service.HoldingsCalculator.Position;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Loads 60-day candle analytics, warnings, and investor flow from Toss Open API with an in-memory TTL cache
 * (10m intraday, 60m after-hours). Gracefully falls back to stored portfolio_prices history when Toss is unconfigured.
 * PER, PBR, the 52-week range and the benchmark's prices come from KIS under the same cache times.
 */
@Slf4j
@Service
@Transactional(readOnly = true)
public class InstrumentInsightServiceImpl implements InstrumentInsightService {

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	private static final Duration INTRADAY_TTL = Duration.ofMinutes(10);
	private static final Duration AFTER_HOURS_TTL = Duration.ofMinutes(60);

	private final InstrumentRepository instrumentRepository;
	private final PriceRepository priceRepository;
	private final LedgerTransactionRepository transactionRepository;
	private final TossInvestClient tossClient;
	private final KisClient kisClient;
	private final Clock clock;
	private final Map<Long, CachedMarketBundle> cache = new ConcurrentHashMap<>();
	private final Map<String, CachedKis> kisCache = new ConcurrentHashMap<>();
	private final Map<String, ClosedDays> closedDaysCache = new ConcurrentHashMap<>();

	@Autowired
	public InstrumentInsightServiceImpl(
			InstrumentRepository instrumentRepository,
			PriceRepository priceRepository,
			LedgerTransactionRepository transactionRepository,
			TossInvestClient tossClient,
			KisClient kisClient
	) {
		this(instrumentRepository, priceRepository, transactionRepository, tossClient, kisClient, Clock.systemUTC());
	}

	InstrumentInsightServiceImpl(
			InstrumentRepository instrumentRepository,
			PriceRepository priceRepository,
			LedgerTransactionRepository transactionRepository,
			TossInvestClient tossClient,
			KisClient kisClient,
			Clock clock
	) {
		this.instrumentRepository = instrumentRepository;
		this.priceRepository = priceRepository;
		this.transactionRepository = transactionRepository;
		this.tossClient = tossClient;
		this.kisClient = kisClient;
		this.clock = clock;
	}

	@Override
	public InstrumentInsightResponse getInsight(Long instrumentId, String rangeParam) {
		Instrument instrument = instrumentRepository.findById(instrumentId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "종목을 찾을 수 없습니다"));

		String range = normalizeRange(rangeParam);
		List<LedgerTransaction> ledger = transactionRepository.findByInstrumentIdOrderByTradeDateAscIdAsc(instrumentId);
		HoldingAggregate holding = holdingAfter(ledger);
		CachedMarketBundle market = loadMarketBundle(instrument, range);
		CandleMetrics metrics = CandleMetricsCalculator.compute(market.candles());

		BigDecimal returnFromAvgPct = null;
		if (holding.avgLocalPrice() != null && holding.avgLocalPrice().signum() > 0 && metrics != null && metrics.latestClose() != null) {
			returnFromAvgPct = metrics.latestClose().subtract(holding.avgLocalPrice())
					.multiply(BigDecimal.valueOf(100))
					.divide(holding.avgLocalPrice(), 2, RoundingMode.HALF_UP);
		}

		List<CandlePoint> sortedPoints = market.candles().stream()
				.sorted(Comparator.comparing(DailyCandle::date))
				.map(CandlePoint::from)
				.toList();

		BigDecimal periodReturnPct = null;
		BigDecimal periodHigh = null;
		BigDecimal periodLow = null;
		if (!sortedPoints.isEmpty()) {
			BigDecimal firstClose = sortedPoints.get(0).close();
			BigDecimal lastClose = sortedPoints.get(sortedPoints.size() - 1).close();
			if (sortedPoints.size() >= 2 && firstClose != null && firstClose.signum() > 0 && lastClose != null) {
				periodReturnPct = lastClose.subtract(firstClose)
						.multiply(BigDecimal.valueOf(100))
						.divide(firstClose, 2, RoundingMode.HALF_UP);
			}
			for (CandlePoint pt : sortedPoints) {
				BigDecimal hi = pt.high() != null ? pt.high() : pt.close();
				BigDecimal lo = pt.low() != null ? pt.low() : pt.close();
				if (hi != null && (periodHigh == null || hi.compareTo(periodHigh) > 0)) {
					periodHigh = hi;
				}
				if (lo != null && (periodLow == null || lo.compareTo(periodLow) < 0)) {
					periodLow = lo;
				}
			}
		}

		return new InstrumentInsightResponse(
				instrument.getId(),
				instrument.getSymbol(),
				instrument.getName(),
				instrument.getMarket(),
				instrument.getTradingCurrency(),
				market.source(),
				range,
				holding.quantity() == null ? null : PortfolioNumbers.plain(holding.quantity()),
				averagePrice(holding),
				returnFromAvgPct,
				periodReturnPct,
				periodHigh,
				periodLow,
				metrics,
				market.warnings(),
				market.investorFlow(),
				valuationOf(instrument, metrics),
				compareWithMarket(instrument, market.candles(), metrics),
				sortedPoints,
				tradesOf(ledger),
				OffsetDateTime.ofInstant(market.fetchedAt(), SEOUL));
	}

	@Override
	public InstrumentInsightResponse getFreshInsight(Long instrumentId) {
		instrumentRepository.findById(instrumentId).ifPresent(instrument -> {
			cache.remove(instrumentId);
			kisCache.remove("valuation:" + instrumentId);
			kisCache.remove("recent:" + instrument.getSymbol());
			Benchmark benchmark = benchmarkFor(instrument);
			if (benchmark != null) {
				kisCache.remove("benchmark:" + benchmark.symbol());
			}
		});
		return getInsight(instrumentId);
	}

	private CachedMarketBundle loadMarketBundle(Instrument instrument, String range) {
		Instant now = clock.instant();
		CachedMarketBundle tossBundle = fetchTossBundleIfConfigured(instrument, now);

		if ("3M".equals(range) && tossBundle != null) {
			return tossBundle;
		}

		LocalDate today = LocalDate.ofInstant(now, SEOUL);
		LocalDate from = switch (range) {
			case "6M" -> today.minusMonths(6);
			case "1Y" -> today.minusYears(1);
			// ponytail: five years is about 13 KIS calls; ask for weekly prices if a longer range is wanted.
			case "ALL" -> today.minusYears(5);
			default -> today.minusMonths(3);
		};
		List<Price> stored = switch (range) {
			case "6M", "1Y" -> priceRepository.findByInstrumentIdAndPriceDateGreaterThanEqualOrderByPriceDateAsc(
					instrument.getId(), from);
			case "ALL" -> priceRepository.findByInstrumentIdOrderByPriceDateAsc(instrument.getId());
			default -> priceRepository.findTop60ByInstrumentIdOrderByPriceDateDesc(instrument.getId());
		};

		NavigableMap<LocalDate, DailyCandle> merged = new TreeMap<>();
		for (Price p : stored) {
			merged.put(p.getPriceDate(),
					new DailyCandle(p.getPriceDate(), p.getClosePrice(), p.getClosePrice(), p.getClosePrice(), p.getClosePrice(), null));
		}
		// Stored closes begin at the first purchase, so the days before it come from KIS.
		history(instrument.getMarket(), instrument.getSymbol(), from).tailMap(from, true).forEach((date, price) -> {
			BigDecimal close = price.closePrice();
			merged.put(date, new DailyCandle(date, orElse(price.open(), close), orElse(price.high(), close),
					orElse(price.low(), close), close, null));
		});
		if (tossBundle != null) {
			tossBundle.candles().forEach(candle -> merged.put(candle.date(), candle));
		}

		List<DailyCandle> candles = List.copyOf(merged.values());
		if (tossBundle != null) {
			return new CachedMarketBundle("TOSS", candles, tossBundle.warnings(), tossBundle.investorFlow(),
					tossBundle.fetchedAt(), tossBundle.expiresAt());
		}
		return new CachedMarketBundle("STORED_PRICES", candles, List.of(), null, now, now);
	}

	private CachedMarketBundle fetchTossBundleIfConfigured(Instrument instrument, Instant now) {
		if (!tossClient.isConfigured()) {
			return null;
		}
		CachedMarketBundle cached = cache.get(instrument.getId());
		if (cached != null && now.isBefore(cached.expiresAt())) {
			return cached;
		}
		try {
			List<DailyCandle> candles = tossClient.fetchDailyCandles(instrument.getSymbol(), 60);
			if (!candles.isEmpty()) {
				List<String> warnings = tossClient.fetchWarnings(instrument.getSymbol());
				InvestorFlow flow = instrument.getMarket() == Market.KRX
						? tossClient.fetchInvestorTrading(instrument.getSymbol())
						: null;
				CachedMarketBundle fresh = new CachedMarketBundle("TOSS", candles, warnings, flow, now,
						now.plus(ttl(instrument.getMarket(), now)));
				cache.put(instrument.getId(), fresh);
				return fresh;
			}
		} catch (RuntimeException exception) {
			log.warn("Toss insight fetch failed for {} (falling back to stored prices): {}",
					instrument.getSymbol(), exception.getMessage());
		}
		return null;
	}

	private Valuation valuationOf(Instrument instrument, CandleMetrics metrics) {
		KisValuation v = fromKis("valuation:" + instrument.getId(), instrument.getMarket(),
				() -> kisClient.fetchValuation(instrument.getMarket(), instrument.getSymbol()));
		if (v == null || (v.per() == null && v.pbr() == null && v.high52w() == null && v.low52w() == null)) {
			return null;
		}
		BigDecimal position = null;
		if (metrics != null && v.high52w() != null && v.low52w() != null && v.high52w().compareTo(v.low52w()) > 0) {
			// The price can be newer than the cached range, so a fresh high still reads as 100.
			position = PortfolioNumbers.share(metrics.latestClose().subtract(v.low52w()), v.high52w().subtract(v.low52w()))
					.max(BigDecimal.ZERO).min(BigDecimal.valueOf(100));
		}
		return new Valuation(v.per(), v.pbr(), v.high52w(), v.low52w(), position);
	}

	/** Null when there is no fair benchmark or its latest day differs from the stock's. */
	private MarketComparison compareWithMarket(Instrument instrument, List<DailyCandle> candles, CandleMetrics metrics) {
		Benchmark benchmark = benchmarkFor(instrument);
		LocalDate lastDay = candles.stream().map(DailyCandle::date).max(Comparator.naturalOrder()).orElse(null);
		if (benchmark == null || metrics == null || metrics.return20dPct() == null || lastDay == null) {
			return null;
		}
		LocalDate today = LocalDate.ofInstant(clock.instant(), SEOUL);
		LocalDate from = today.minusDays(120);
		List<KisDailyPrice> prices = fromKis("benchmark:" + benchmark.symbol(), benchmark.market(),
				() -> dailyPrices(benchmark.market(), benchmark.symbol(), from, today));
		if (prices == null) {
			return null;
		}
		List<DailyCandle> sameDays = prices.stream()
				.filter(price -> !price.date().isAfter(lastDay))
				.map(price -> new DailyCandle(price.date(), null, null, null, price.closePrice(), null))
				.toList();
		CandleMetrics market = CandleMetricsCalculator.compute(sameDays);
		if (market == null || market.return20dPct() == null || !sameDays.get(sameDays.size() - 1).date().equals(lastDay)) {
			return null;
		}
		return new MarketComparison(benchmark.label(), metrics.return20dPct().subtract(market.return20dPct()),
				metrics.return60dPct() == null || market.return60dPct() == null
						? null
						: metrics.return60dPct().subtract(market.return60dPct()));
	}

	@Override
	public IndexHistory indexHistory(Instrument instrument, LocalDate from) {
		Benchmark benchmark = benchmarkFor(instrument);
		return benchmark == null
				? null
				: new IndexHistory(benchmark.label(), closes(benchmark.market(), benchmark.symbol(), from));
	}

	@Override
	public NavigableMap<LocalDate, BigDecimal> closes(Market market, String symbol, LocalDate from) {
		NavigableMap<LocalDate, BigDecimal> closes = new TreeMap<>();
		history(market, symbol, from).forEach((date, price) -> closes.put(date, price.closePrice()));
		return closes;
	}

	/** Closed days from the cache plus the last few days as they stand now. Empty when KIS is not set up or failed. */
	private NavigableMap<LocalDate, KisDailyPrice> history(Market market, String symbol, LocalDate from) {
		NavigableMap<LocalDate, KisDailyPrice> days = new TreeMap<>(closedDays(market, symbol, from).tailMap(from.minusDays(10), true));
		LocalDate today = LocalDate.ofInstant(clock.instant(), SEOUL);
		List<KisDailyPrice> recent = fromKis("recent:" + symbol, market, () -> dailyPrices(market, symbol, today.minusDays(10), today));
		if (recent != null) {
			recent.forEach(price -> days.put(price.date(), price));
		}
		return days;
	}

	/**
	 * Kept until the market closes another day, and shared by every range: a longer one only asks for what is older.
	 * Not stored for good, because a stock split changes past prices too.
	 */
	private NavigableMap<LocalDate, KisDailyPrice> closedDays(Market market, String symbol, LocalDate from) {
		if (!kisClient.isConfigured()) {
			return new TreeMap<>();
		}
		Instant now = clock.instant();
		LocalDate lastClosed = MarketDataSyncServiceImpl.latestClosedTradingDay(market, now);
		ClosedDays cached = closedDaysCache.get(symbol);
		if (cached != null && !cached.lastClosed().equals(lastClosed)) {
			cached = null;
		}
		if (cached != null && !cached.from().isAfter(from) && now.isBefore(cached.retryAt())) {
			return cached.days();
		}
		NavigableMap<LocalDate, KisDailyPrice> days = new TreeMap<>(cached == null ? Map.of() : cached.days());
		boolean failed = false;
		try {
			// KIS answers with about 100 days at a time, newest first. Start early so a holiday still has a price before it.
			while (days.isEmpty() || days.firstKey().isAfter(from)) {
				int before = days.size();
				LocalDate to = days.isEmpty() ? lastClosed : days.firstKey().minusDays(1);
				dailyPrices(market, symbol, from.minusDays(10), to).forEach(price -> days.put(price.date(), price));
				if (days.size() == before) {
					break;
				}
			}
		} catch (RuntimeException exception) {
			log.warn("KIS history lookup failed for {}: {}", symbol, exception.getMessage());
			failed = true;
		}
		closedDaysCache.put(symbol, new ClosedDays(lastClosed,
				cached != null && cached.from().isBefore(from) ? cached.from() : from,
				failed || days.isEmpty() ? now.plus(INTRADAY_TTL) : Instant.MAX, days));
		return days;
	}

	private static BigDecimal orElse(BigDecimal value, BigDecimal fallback) {
		return value == null ? fallback : value;
	}

	private List<KisDailyPrice> dailyPrices(Market market, String symbol, LocalDate from, LocalDate to) {
		return market == Market.KRX
				? kisClient.fetchDomesticDailyPrices(symbol, from, to)
				: kisClient.fetchOverseasDailyPrices(market, symbol, from, to);
	}

	/**
	 * Index funds stand in for the indexes, so both sides trade in the same currency on the same days. A US fund
	 * listed in Korea is compared with an S&P 500 fund listed in Korea. Bonds and other regions have no benchmark.
	 */
	private static Benchmark benchmarkFor(Instrument instrument) {
		if (instrument.getUnderlyingAssetClass() != AssetClass.EQUITY) {
			return null;
		}
		if (instrument.getMarket() != Market.KRX) {
			return new Benchmark("SPY", Market.AMEX, "미국 S&P500");
		}
		if (instrument.getExposureRegion() == Region.KR) {
			return new Benchmark("069500", Market.KRX, "코스피200");
		}
		return instrument.getExposureRegion() == Region.US ? new Benchmark("360750", Market.KRX, "국내 상장 S&P500") : null;
	}

	/** Null when KIS is not set up or the call failed; a failure is remembered so one outage does not slow every request. */
	@SuppressWarnings("unchecked")
	private <T> T fromKis(String key, Market market, Supplier<T> call) {
		if (!kisClient.isConfigured()) {
			return null;
		}
		Instant now = clock.instant();
		CachedKis cached = kisCache.get(key);
		if (cached == null || !now.isBefore(cached.expiresAt())) {
			T value = null;
			try {
				value = call.get();
			} catch (RuntimeException exception) {
				log.warn("KIS {} lookup failed: {}", key, exception.getMessage());
			}
			cached = new CachedKis(value, now.plus(value == null ? INTRADAY_TTL : ttl(market, now)));
			kisCache.put(key, cached);
		}
		return (T) cached.value();
	}

	private static Duration ttl(Market market, Instant now) {
		return PortfolioMarketHours.collectionDue(market, ZonedDateTime.ofInstant(now, SEOUL)) ? INTRADAY_TTL : AFTER_HOURS_TTL;
	}

	private static String normalizeRange(String raw) {
		if (raw == null || raw.isBlank()) {
			return "3M";
		}
		return switch (raw.trim().toUpperCase(Locale.ROOT)) {
			case "6M" -> "6M";
			case "1Y" -> "1Y";
			case "ALL" -> "ALL";
			default -> "3M";
		};
	}

	/** Newest first. */
	private static List<TradeRecord> tradesOf(List<LedgerTransaction> ledger) {
		List<TradeRecord> trades = new ArrayList<>();
		for (int i = 0; i < ledger.size(); i++) {
			LedgerTransaction entry = ledger.get(i);
			if (entry.getType() == TransactionType.DIVIDEND) {
				continue;
			}
			// ponytail: replays from the start for every row; fine for hundreds of trades of one stock.
			HoldingAggregate after = holdingAfter(ledger.subList(0, i + 1));
			trades.add(0, new TradeRecord(entry.getId(), entry.getTradeDate(), entry.getType(), entry.getAccountId(),
					PortfolioNumbers.plain(entry.getQuantity()), PortfolioNumbers.plain(entry.getPrice()),
					after.quantity() == null ? BigDecimal.ZERO : PortfolioNumbers.plain(after.quantity()),
					averagePrice(after), entry.getMemo()));
		}
		return trades;
	}

	private static BigDecimal averagePrice(HoldingAggregate holding) {
		return holding.avgLocalPrice() == null
				? null
				: PortfolioNumbers.plain(holding.avgLocalPrice().setScale(4, RoundingMode.HALF_UP));
	}

	/** All accounts together. The ledger holds one stock's transactions in replay order. */
	private static HoldingAggregate holdingAfter(List<LedgerTransaction> ledger) {
		BigDecimal qty = BigDecimal.ZERO;
		BigDecimal costLocal = BigDecimal.ZERO;
		for (Position pos : HoldingsCalculator.replay(ledger).positions().values()) {
			if (pos.quantity().signum() > 0) {
				qty = qty.add(pos.quantity());
				costLocal = costLocal.add(pos.costLocal());
			}
		}
		if (qty.signum() <= 0) {
			return new HoldingAggregate(null, null);
		}
		return new HoldingAggregate(qty, costLocal.divide(qty, HoldingsCalculator.SCALE, RoundingMode.HALF_UP));
	}

	private record HoldingAggregate(BigDecimal quantity, BigDecimal avgLocalPrice) {
	}

	private record Benchmark(String symbol, Market market, String label) {
	}

	private record ClosedDays(LocalDate lastClosed, LocalDate from, Instant retryAt, NavigableMap<LocalDate, KisDailyPrice> days) {
	}

	private record CachedKis(Object value, Instant expiresAt) {
	}

	private record CachedMarketBundle(
			String source,
			List<DailyCandle> candles,
			List<String> warnings,
			InvestorFlow investorFlow,
			Instant fetchedAt,
			Instant expiresAt
	) {
	}
}
