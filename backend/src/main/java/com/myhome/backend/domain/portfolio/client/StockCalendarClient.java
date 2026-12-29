package com.myhome.backend.domain.portfolio.client;

import com.myhome.backend.domain.portfolio.config.PortfolioProperties;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.HtmlUtils;

/**
 * Earnings dates from Alpha Vantage, and events from a company's own investor page. Nasdaq's calendar is left out on
 * purpose: it does not answer automated callers (checked 2026-12-29).
 */
@Component
public class StockCalendarClient {

	/** Companies whose investor site answered with an event feed when checked on 2026-12-29. Add others here. */
	private static final Map<String, String> COMPANY_FEEDS = Map.of(
			"NVDA", "https://investor.nvidia.com/rss/event.aspx",
			"AAPL", "https://investor.apple.com/rss/event.aspx",
			"AMZN", "https://ir.aboutamazon.com/rss/event.aspx",
			"GOOGL", "https://abc.xyz/rss/event.aspx",
			"MU", "https://investors.micron.com/rss/event.aspx",
			"META", "https://investor.atmeta.com/rss/event.aspx",
			"NFLX", "https://ir.netflix.net/rss/event.aspx",
			"QCOM", "https://investor.qualcomm.com/rss/event.aspx");
	private static final DateTimeFormatter FEED_DATE = DateTimeFormatter.ofPattern("M/d/yyyy");
	private static final Pattern FEED_ITEM = Pattern.compile(
			"(?s)<item>.*?<title>\\s*(\\d{1,2}/\\d{1,2}/\\d{4})\\s*:\\s*(.*?)</title>.*?<link>(.*?)</link>.*?</item>");
	/** The free key allows 25 calls a day; one call covers every company. */
	private static final Duration ALPHA_TTL = Duration.ofHours(20);

	private final RestClient restClient;
	private final String alphaVantageUrl;
	private final String alphaVantageKey;
	private Map<String, LocalDate> alphaDates = Map.of();
	private Instant alphaLoadedAt = Instant.EPOCH;

	@Autowired
	public StockCalendarClient(PortfolioProperties properties, @Value("${portfolio.alpha-vantage-key:}") String alphaVantageKey) {
		this(RestClient.builder().requestFactory(timeouts(properties.effectiveRequestTimeout().multipliedBy(3)))
						.defaultHeader(HttpHeaders.USER_AGENT, "stock-calendar/1.0").build(),
				"https://www.alphavantage.co", alphaVantageKey);
	}

	StockCalendarClient(RestClient restClient, String alphaVantageUrl, String alphaVantageKey) {
		this.restClient = restClient;
		this.alphaVantageUrl = alphaVantageUrl;
		this.alphaVantageKey = alphaVantageKey;
	}

	public record CompanyEvent(LocalDate date, String title, String url) {

		public boolean isEarnings() {
			String lower = title.toLowerCase(Locale.ROOT);
			return lower.contains("earnings") || lower.contains("quarter") && lower.contains("result");
		}
	}

	/** Null without a key or when the company is not listed there. */
	public synchronized LocalDate alphaVantageEarningsDate(String symbol) {
		if (!StringUtils.hasText(alphaVantageKey)) {
			return null;
		}
		if (alphaLoadedAt.isBefore(Instant.now().minus(ALPHA_TTL))) {
			String csv = restClient.get()
					.uri(alphaVantageUrl + "/query?function=EARNINGS_CALENDAR&horizon=3month&apikey={key}", alphaVantageKey)
					.retrieve().body(String.class);
			// It answers 200 with a JSON note when the key is wrong or used up.
			if (csv == null || !csv.startsWith("symbol,")) {
				throw new IllegalStateException("Alpha Vantage 달력을 받지 못했습니다 (키 또는 하루 한도 확인)");
			}
			Map<String, LocalDate> loaded = new HashMap<>();
			for (String line : csv.split("\\R")) {
				Matcher row = Pattern.compile("^([^,]+),.*?,(\\d{4}-\\d{2}-\\d{2}),").matcher(line);
				if (row.find()) {
					loaded.putIfAbsent(row.group(1), LocalDate.parse(row.group(2)));
				}
			}
			alphaDates = loaded;
			alphaLoadedAt = Instant.now();
		}
		return alphaDates.get(symbol);
	}

	/** Empty for companies without a known feed. */
	public List<CompanyEvent> companyEvents(String symbol) {
		String url = COMPANY_FEEDS.get(symbol);
		if (url == null) {
			return List.of();
		}
		String xml = restClient.get().uri(url).retrieve().body(String.class);
		List<CompanyEvent> events = new ArrayList<>();
		Matcher matcher = FEED_ITEM.matcher(xml == null ? "" : xml);
		while (matcher.find()) {
			String link = HtmlUtils.htmlUnescape(matcher.group(3)).trim();
			events.add(new CompanyEvent(LocalDate.parse(matcher.group(1), FEED_DATE),
					HtmlUtils.htmlUnescape(matcher.group(2)).trim(), link.startsWith("https://") ? link : null));
		}
		return events;
	}

	private static SimpleClientHttpRequestFactory timeouts(Duration timeout) {
		SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(timeout);
		factory.setReadTimeout(timeout);
		return factory;
	}
}
