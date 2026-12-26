package com.myhome.backend.domain.alex;

import com.myhome.backend.domain.alex.AlexWeatherService.WeatherBrief;
import com.myhome.backend.domain.portfolio.client.KisClient;
import com.myhome.backend.domain.portfolio.client.KisClient.KisQuote;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.service.PortfolioMarketCalendar;
import com.myhome.backend.domain.portfolio.service.PortfolioMarketHours;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** The four prices on Alex's clock. A price that cannot be read keeps its last real value and the time it is from. */
@Slf4j
@Service
public class AlexMarketService {

	/** A little under the five minutes at which the phone asks, so that every question gets new prices. */
	private static final Duration FRESH_FOR = Duration.ofMinutes(4);
	private static final long DEFAULT_CALL_INTERVAL_MS = 220L;

	public enum Session { KR_OPEN, US_OPEN, CLOSED, HOLIDAY }

	/** Price, change and time are null until the price has been read once. */
	public record QuoteResponse(String name, String currency, BigDecimal price, BigDecimal changePct, Instant asOf) {
	}

	public record MarketResponse(Session session, List<QuoteResponse> quotes, WeatherBrief weather) {
		public MarketResponse(Session session, List<QuoteResponse> quotes) {
			this(session, quotes, null);
		}
	}

	private record Source(String name, String currency, Supplier<KisQuote> read) {
	}

	private final KisClient kisClient;
	private final Clock clock;
	private final long callIntervalMs;
	private final List<Source> sources;
	private List<QuoteResponse> quotes;
	private Instant readAt;

	@Autowired
	public AlexMarketService(KisClient kisClient) {
		this(kisClient, Clock.systemUTC(), DEFAULT_CALL_INTERVAL_MS);
	}

	AlexMarketService(KisClient kisClient, Clock clock) {
		this(kisClient, clock, 0L);
	}

	AlexMarketService(KisClient kisClient, Clock clock, long callIntervalMs) {
		this.kisClient = kisClient;
		this.clock = clock;
		this.callIntervalMs = callIntervalMs;
		this.sources = List.of(
				new Source("KOSPI", null, () -> kisClient.fetchDomesticIndex("0001")),
				new Source("NASDAQ", null, () -> kisClient.fetchOverseasIndex("COMP")),
				new Source("USD/KRW", null, kisClient::fetchWonPerDollar),
				new Source("NVDA", "USD", () -> kisClient.fetchOverseasQuote(Market.NASDAQ, "NVDA")));
		this.quotes = sources.stream().map(source -> new QuoteResponse(source.name(), source.currency(), null, null, null)).toList();
	}

	/** ponytail: one lock for all callers; there is one phone. */
	public synchronized MarketResponse market() {
		Instant now = clock.instant();
		if (kisClient.isConfigured() && (readAt == null || Duration.between(readAt, now).compareTo(FRESH_FOR) >= 0)) {
			quotes = readAll(now);
			readAt = now;
		}
		return new MarketResponse(session(now.atZone(PortfolioMarketHours.zone(Market.KRX))), quotes);
	}

	private List<QuoteResponse> readAll(Instant now) {
		List<QuoteResponse> read = new ArrayList<>();
		for (int i = 0; i < sources.size(); i++) {
			if (i > 0) {
				pause();
			}
			Source source = sources.get(i);
			try {
				KisQuote quote = source.read().get();
				read.add(new QuoteResponse(source.name(), source.currency(), quote.price(), quote.dailyChangePct(), now));
			} catch (RuntimeException exception) {
				log.warn("Alex could not read {}: {}", source.name(), exception.getMessage());
				read.add(quotes.get(i));
			}
		}
		return List.copyOf(read);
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

	static Session session(ZonedDateTime seoul) {
		if (PortfolioMarketHours.isOpen(Market.KRX, seoul)) {
			return Session.KR_OPEN;
		}
		if (PortfolioMarketHours.isOpen(Market.NASDAQ, seoul)) {
			return Session.US_OPEN;
		}
		LocalDate today = seoul.toLocalDate();
		boolean holiday = !PortfolioMarketCalendar.isWeekend(today) && PortfolioMarketCalendar.isHoliday(Market.KRX, today);
		return holiday ? Session.HOLIDAY : Session.CLOSED;
	}
}
