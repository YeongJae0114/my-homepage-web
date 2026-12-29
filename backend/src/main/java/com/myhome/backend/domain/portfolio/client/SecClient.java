package com.myhome.backend.domain.portfolio.client;

import com.myhome.backend.domain.portfolio.config.PortfolioProperties;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.HtmlUtils;
import tools.jackson.databind.JsonNode;

/** US company filings from the SEC's free public data. No key; at most ten calls a second are allowed. */
@Component
public class SecClient {

	private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
	private static final Duration TICKER_TTL = Duration.ofDays(1);
	private static final int MAX_TEXT = 14_000;
	/** Well under the limit of ten calls a second. */
	private static final long CALL_INTERVAL_MILLIS = 200;
	/** The SEC lifts a rate block once the caller has been quiet for ten minutes. */
	private static final Duration BLOCK_PAUSE = Duration.ofMinutes(11);

	private final RestClient restClient;
	private final String dataUrl;
	private final String wwwUrl;
	private Map<String, String> cikByTicker = Map.of();
	private Instant tickersLoadedAt = Instant.EPOCH;
	/** Per address: the SEC can refuse the ticker list and documents while the filing lists still answer. */
	private final Map<String, Instant> blockedUntil = new HashMap<>();

	/** The SEC asks callers to name themselves with a contact; that goes in SEC_USER_AGENT. */
	@Autowired
	public SecClient(PortfolioProperties properties, @Value("${portfolio.sec-user-agent:}") String userAgent) {
		this(RestClient.builder().requestFactory(timeouts(properties.effectiveRequestTimeout().multipliedBy(3)))
				.defaultHeader(HttpHeaders.USER_AGENT, userAgent.isBlank() ? "stock-calendar/1.0" : userAgent.trim()).build(), "https://data.sec.gov", "https://www.sec.gov");
	}

	SecClient(RestClient restClient, String dataUrl, String wwwUrl) {
		this.restClient = restClient;
		this.dataUrl = dataUrl;
		this.wwwUrl = wwwUrl;
	}

	/** reportDate is the end of the period a report covers; null for most other forms. */
	public record SecFiling(String accession, String form, String items, Instant acceptedAt, LocalDate reportDate, String document) {

		public LocalDate filedOn() {
			return LocalDate.ofInstant(acceptedAt, NEW_YORK);
		}
	}

	/** Ten-digit company number, or null when the SEC does not list the ticker (ETFs, for example). */
	public synchronized String findCik(String ticker) {
		if (cikByTicker.isEmpty() || tickersLoadedAt.isBefore(Instant.now().minus(TICKER_TTL))) {
			Map<String, String> loaded = new HashMap<>();
			for (JsonNode company : get(wwwUrl + "/files/company_tickers.json")) {
				loaded.put(company.path("ticker").asString(), "%010d".formatted(company.path("cik_str").asLong()));
			}
			if (loaded.isEmpty()) {
				throw new IllegalStateException("SEC 회사 목록이 비어 있습니다");
			}
			cikByTicker = loaded;
			tickersLoadedAt = Instant.now();
		}
		// The SEC writes BRK-B where brokers write BRK.B or BRK/B.
		return cikByTicker.get(ticker.toUpperCase(Locale.ROOT).replace('.', '-').replace('/', '-'));
	}

	/** Newest first; the last thousand or so filings. */
	public List<SecFiling> fetchFilings(String cik) {
		JsonNode recent = get(dataUrl + "/submissions/CIK" + cik + ".json").path("filings").path("recent");
		JsonNode forms = recent.path("form");
		if (!forms.isArray() || forms.isEmpty()) {
			throw new IllegalStateException("SEC 공시 목록이 비어 있습니다");
		}
		List<SecFiling> filings = new ArrayList<>();
		for (int i = 0; i < forms.size(); i++) {
			String reportDate = recent.path("reportDate").path(i).asString("");
			filings.add(new SecFiling(
					recent.path("accessionNumber").path(i).asString(),
					forms.path(i).asString(),
					recent.path("items").path(i).asString(""),
					Instant.parse(recent.path("acceptanceDateTime").path(i).asString()),
					reportDate.isEmpty() ? null : LocalDate.parse(reportDate),
					recent.path("primaryDocument").path(i).asString("")));
		}
		return filings;
	}

	public String pageUrl(String cik, SecFiling filing) {
		return folder(cik, filing.accession()) + "/" + filing.accession() + "-index.html";
	}

	/** Plain text of the filing itself plus its press release, shortened. */
	public String fetchText(String cik, String accession) {
		String folder = folder(cik, accession);
		StringBuilder text = new StringBuilder();
		List<String> names = new ArrayList<>();
		for (JsonNode item : get(folder + "/index.json").path("directory").path("item")) {
			String name = item.path("name").asString("");
			String lower = name.toLowerCase(Locale.ROOT);
			if (lower.endsWith(".htm") && !lower.matches("r\\d+\\.htm")) {
				names.add(name);
			}
		}
		// Each document gets its share, or a long cover page would leave no room for the release.
		int share = MAX_TEXT / Math.max(1, Math.min(3, names.size()));
		for (String name : names.subList(0, Math.min(3, names.size()))) {
			String plain = plainText(get(folder + "/" + name, String.class));
			text.append(plain, 0, Math.min(share, plain.length())).append("\n\n");
		}
		return text.toString();
	}

	static String plainText(String html) {
		return HtmlUtils.htmlUnescape(html
						.replaceAll("(?is)<(script|style|ix:header)[^>]*>.*?</\\1>", " ")
						.replaceAll("(?s)<[^>]+>", " "))
				.replaceAll("[\\s\\u00a0]+", " ").trim();
	}

	private String folder(String cik, String accession) {
		return wwwUrl + "/Archives/edgar/data/" + Long.parseLong(cik) + "/" + accession.replace("-", "");
	}

	private JsonNode get(String url) {
		return get(url, JsonNode.class);
	}

	/** Every call goes through here, one at a time. */
	private synchronized <T> T get(String url, Class<T> type) {
		String address = url.startsWith(wwwUrl) ? wwwUrl : dataUrl;
		if (Instant.now().isBefore(blockedUntil.getOrDefault(address, Instant.EPOCH))) {
			throw new IllegalStateException("SEC가 접근을 잠시 막아 쉬는 중입니다");
		}
		try {
			Thread.sleep(CALL_INTERVAL_MILLIS);
			T body = restClient.get().uri(url).retrieve().body(type);
			if (body == null) {
				throw new IllegalStateException("SEC 응답이 비어 있습니다");
			}
			return body;
		} catch (HttpClientErrorException.Forbidden | HttpClientErrorException.TooManyRequests exception) {
			blockedUntil.put(address, Instant.now().plus(BLOCK_PAUSE));
			throw new IllegalStateException("SEC가 접근을 막았습니다 (HTTP " + exception.getStatusCode().value() + "). 계속되면 SEC_USER_AGENT에 연락처를 넣어 주세요");
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("중단되었습니다", exception);
		}
	}

	private static SimpleClientHttpRequestFactory timeouts(Duration timeout) {
		SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(timeout);
		factory.setReadTimeout(timeout);
		return factory;
	}
}
