package com.myhome.backend.domain.portfolio.client;

import com.myhome.backend.domain.portfolio.config.PortfolioProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.Month;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** When the Fed announces its rate, read from its own calendar page because the dates do get moved. */
@Slf4j
@Component
public class FomcCalendar {

	private static final String PAGE = "https://www.federalreserve.gov/monetarypolicy/fomccalendars.htm";
	private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
	/** The decision comes out on the last day of a meeting. */
	private static final LocalTime ANNOUNCED = LocalTime.of(14, 0);
	private static final Duration KEEP = Duration.ofHours(12);
	private static final Duration RETRY = Duration.ofMinutes(20);
	private static final Pattern PART = Pattern.compile("(\\d{4}) FOMC Meetings"
			+ "|fomc-meeting__month[^>]*>\\s*<strong>([^<]+)</strong>"
			+ "|fomc-meeting__date[^>]*>\\s*(?:\\d+-)?(\\d+)\\*?\\s*<"
			+ "|>\\s*(Monetary Policy Strategy Meeting)");

	private final RestClient restClient;
	private final Clock clock;
	private List<Instant> decisions = List.of();
	private Instant until = Instant.MIN;

	@Autowired
	public FomcCalendar(PortfolioProperties properties) {
		this(RestClient.builder().requestFactory(timeouts(properties.effectiveRequestTimeout())).build(), Clock.systemUTC());
	}

	FomcCalendar(RestClient restClient, Clock clock) {
		this.restClient = restClient;
		this.clock = clock;
	}

	/** Null when the page could not be read or lists no later meeting. After a failure the last good dates stay. */
	public synchronized Instant next() {
		Instant now = clock.instant();
		if (!now.isBefore(until)) {
			try {
				decisions = parse(restClient.get().uri(PAGE).retrieve().body(String.class));
				until = now.plus(KEEP);
			} catch (RuntimeException exception) {
				log.warn("Fed calendar unavailable: {}", exception.toString());
				until = now.plus(RETRY);
			}
		}
		return decisions.stream().filter(now::isBefore).min(Instant::compareTo).orElse(null);
	}

	private static List<Instant> parse(String page) {
		List<Instant> found = new ArrayList<>();
		int year = 0;
		Month month = null;
		Matcher part = PART.matcher(page);
		while (part.find()) {
			if (part.group(1) != null) {
				year = Integer.parseInt(part.group(1));
			} else if (part.group(2) != null) {
				month = month(part.group(2));
			} else if (part.group(3) != null) {
				found.add(LocalDate.of(year, month, Integer.parseInt(part.group(3))).atTime(ANNOUNCED).atZone(NEW_YORK).toInstant());
			} else {
				// This meeting talks about strategy and decides nothing.
				found.remove(found.size() - 1);
			}
		}
		if (found.isEmpty()) {
			throw new IllegalStateException("no meetings on the page");
		}
		return found;
	}

	/** "January", or "April/May" and "Jan/Feb" for a meeting that ends in the next month. */
	private static Month month(String text) {
		String last = text.substring(text.lastIndexOf('/') + 1).trim().substring(0, 3).toUpperCase(Locale.ROOT);
		return Arrays.stream(Month.values()).filter(month -> month.name().startsWith(last)).findFirst().orElseThrow();
	}

	private static SimpleClientHttpRequestFactory timeouts(Duration timeout) {
		SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(timeout);
		factory.setReadTimeout(timeout);
		return factory;
	}
}
