package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.client.TossInvestClient;
import com.myhome.backend.domain.portfolio.client.TossInvestClient.InvestorFlow;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.CandlePoint;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.InstrumentInsightResponse;
import com.myhome.backend.domain.portfolio.dto.PortfolioNumbers;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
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
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Loads 60-day candle analytics, warnings, and investor flow from Toss Open API with an in-memory TTL cache
 * (10m intraday, 60m after-hours). Gracefully falls back to stored portfolio_prices history when Toss is unconfigured.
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
	private final Clock clock;
	private final Map<Long, CachedMarketBundle> cache = new ConcurrentHashMap<>();

	@Autowired
	public InstrumentInsightServiceImpl(
			InstrumentRepository instrumentRepository,
			PriceRepository priceRepository,
			LedgerTransactionRepository transactionRepository,
			TossInvestClient tossClient
	) {
		this(instrumentRepository, priceRepository, transactionRepository, tossClient, Clock.systemUTC());
	}

	InstrumentInsightServiceImpl(
			InstrumentRepository instrumentRepository,
			PriceRepository priceRepository,
			LedgerTransactionRepository transactionRepository,
			TossInvestClient tossClient,
			Clock clock
	) {
		this.instrumentRepository = instrumentRepository;
		this.priceRepository = priceRepository;
		this.transactionRepository = transactionRepository;
		this.tossClient = tossClient;
		this.clock = clock;
	}

	@Override
	public InstrumentInsightResponse getInsight(Long instrumentId) {
		Instrument instrument = instrumentRepository.findById(instrumentId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "종목을 찾을 수 없습니다"));

		HoldingAggregate holding = holdingFor(instrumentId);
		CachedMarketBundle market = loadMarketBundle(instrument);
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

		return new InstrumentInsightResponse(
				instrument.getId(),
				instrument.getSymbol(),
				instrument.getName(),
				instrument.getMarket(),
				instrument.getTradingCurrency(),
				market.source(),
				holding.quantity() == null ? null : PortfolioNumbers.plain(holding.quantity()),
				holding.avgLocalPrice() == null ? null : PortfolioNumbers.plain(holding.avgLocalPrice().setScale(4, RoundingMode.HALF_UP)),
				returnFromAvgPct,
				metrics,
				market.warnings(),
				market.investorFlow(),
				sortedPoints,
				OffsetDateTime.ofInstant(market.fetchedAt(), SEOUL));
	}

	private CachedMarketBundle loadMarketBundle(Instrument instrument) {
		Instant now = clock.instant();
		if (tossClient.isConfigured()) {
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
					Duration ttl = PortfolioMarketHours.collectionDue(instrument.getMarket(), ZonedDateTime.ofInstant(now, SEOUL))
							? INTRADAY_TTL
							: AFTER_HOURS_TTL;
					CachedMarketBundle fresh = new CachedMarketBundle("TOSS", candles, warnings, flow, now, now.plus(ttl));
					cache.put(instrument.getId(), fresh);
					return fresh;
				}
			} catch (RuntimeException exception) {
				log.warn("Toss insight fetch failed for {} (falling back to stored prices): {}",
						instrument.getSymbol(), exception.getMessage());
			}
		}

		List<Price> stored = priceRepository.findTop60ByInstrumentIdOrderByPriceDateDesc(instrument.getId());
		List<DailyCandle> fallbackCandles = stored.stream()
				.map(p -> new DailyCandle(p.getPriceDate(), p.getClosePrice(), p.getClosePrice(), p.getClosePrice(), p.getClosePrice(), null))
				.sorted(Comparator.comparing(DailyCandle::date))
				.toList();
		return new CachedMarketBundle("STORED_PRICES", fallbackCandles, List.of(), null, now, now);
	}

	private HoldingAggregate holdingFor(Long instrumentId) {
		BigDecimal qty = BigDecimal.ZERO;
		BigDecimal costLocal = BigDecimal.ZERO;
		for (Position pos : HoldingsCalculator.replay(transactionRepository.findAllByOrderByTradeDateAscIdAsc()).positions().values()) {
			if (instrumentId.equals(pos.instrumentId()) && pos.quantity().signum() > 0) {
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
