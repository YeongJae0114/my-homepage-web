package com.myhome.backend.domain.portfolio.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender.DiscordEmbedMessage;
import com.myhome.backend.domain.portfolio.client.KisTokenStore.CachedToken;
import com.myhome.backend.domain.portfolio.config.PortfolioProperties;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.EventType;
import com.myhome.backend.domain.portfolio.service.CandleMetricsCalculator.DailyCandle;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * Toss Securities Open API, READ-ONLY market & stock insights.
 * Deliberately contains no order or X-Tossinvest-Account calls.
 * Caches OAuth2 tokens in PostgreSQL (provider='TOSS') and alerts via Discord once per day on HTTP 403 (IP whitelist mismatch).
 */
@Slf4j
@Component
public class TossInvestClient {

	static final String PROVIDER_ID = "TOSS";
	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	private static final Duration TOKEN_REFRESH_MARGIN = Duration.ofMinutes(10);
	private static final int MAX_RATE_LIMIT_RETRIES = 2;
	private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE = new ParameterizedTypeReference<>() {
	};

	private final PortfolioProperties.Toss properties;
	private final RestClient restClient;
	private final KisTokenStore tokenStore;
	private final IntegrationStatus integrationStatus;
	private final DiscordNotificationSender discordSender;
	private final Clock clock;
	private final long backoffMillis;
	private final String keyFingerprint;
	private final AtomicReference<LocalDate> lastForbiddenAlertDate = new AtomicReference<>();
	private final Map<LocalDate, LocalDate> krLastBusinessDays = new ConcurrentHashMap<>();
	private CachedToken cachedToken;

	@Autowired
	public TossInvestClient(
			PortfolioProperties properties,
			KisTokenStore tokenStore,
			IntegrationStatus integrationStatus,
			DiscordNotificationSender discordSender
	) {
		this(properties.effectiveToss(),
				RestClient.builder()
						.baseUrl(properties.effectiveToss().effectiveBaseUrl())
						.requestFactory(timeouts(properties.effectiveRequestTimeout()))
						.build(),
				tokenStore, integrationStatus, discordSender, Clock.systemUTC(), 600L);
	}

	public TossInvestClient(
			PortfolioProperties.Toss properties,
			RestClient restClient,
			KisTokenStore tokenStore,
			IntegrationStatus integrationStatus,
			DiscordNotificationSender discordSender,
			Clock clock,
			long backoffMillis
	) {
		this.properties = properties;
		this.restClient = restClient;
		this.tokenStore = tokenStore;
		this.integrationStatus = integrationStatus;
		this.discordSender = discordSender;
		this.clock = clock;
		this.backoffMillis = backoffMillis;
		this.keyFingerprint = KisClient.fingerprint(properties.effectiveBaseUrl(), properties.clientId());
	}

	public boolean isConfigured() {
		return properties.configured();
	}

	public Map<String, TossStockMeta> fetchStocks(Collection<String> symbols) {
		if (!isConfigured() || symbols == null || symbols.isEmpty()) {
			return Map.of();
		}
		String joined = String.join(",", symbols);
		Map<String, Object> body = executeGet("/api/v1/stocks", () -> restClient.get()
				.uri(uri -> uri.path("/api/v1/stocks").queryParam("symbols", joined).build())
				.headers(this::authorize)
				.retrieve()
				.body(MAP_TYPE));
		Map<String, TossStockMeta> out = new LinkedHashMap<>();
		for (Map<String, Object> item : extractList(body, "stocks", "items", "data")) {
			String sym = text(item, "symbol", "code");
			if (StringUtils.hasText(sym)) {
				out.put(sym.toUpperCase(), new TossStockMeta(
						sym,
						text(item, "name", "koreanName", "displayName"),
						text(item, "currency"),
						text(item, "market", "exchange")));
			}
		}
		return out;
	}

	public List<DailyCandle> fetchDailyCandles(String symbol, int count) {
		if (!isConfigured()) {
			return List.of();
		}
		Map<String, Object> body = executeGet("/api/v1/candles:" + symbol, () -> restClient.get()
				.uri(uri -> uri.path("/api/v1/candles")
						.queryParam("symbol", symbol)
						.queryParam("interval", "1d")
						.queryParam("count", Math.min(Math.max(count, 1), 200))
						.build())
				.headers(this::authorize)
				.retrieve()
				.body(MAP_TYPE));

		List<DailyCandle> candles = new ArrayList<>();
		for (Map<String, Object> row : extractList(body, "candles", "items", "data")) {
			LocalDate date = parseDate(text(row, "timestamp", "date", "dt", "baseDate"));
			BigDecimal close = decimal(row, "closePrice", "close", "last");
			if (date == null || close == null || close.signum() <= 0) {
				continue;
			}
			BigDecimal open = decimalOrDefault(row, close, "openPrice", "open");
			BigDecimal high = decimalOrDefault(row, close, "highPrice", "high");
			BigDecimal low = decimalOrDefault(row, close, "lowPrice", "low");
			BigDecimal volume = decimalOrDefault(row, BigDecimal.ZERO, "volume", "accTradeVolume");
			candles.add(new DailyCandle(date, open, high, low, close, volume));
		}
		integrationStatus.record(IntegrationStatus.TOSS, true, "최근 조회 정상 (%s 일봉 %d개)".formatted(symbol, candles.size()));
		return candles;
	}

	public List<String> fetchWarnings(String symbol) {
		if (!isConfigured()) {
			return List.of();
		}
		try {
			Map<String, Object> body = executeGet("/api/v1/stocks/warnings:" + symbol, () -> restClient.get()
					.uri("/api/v1/stocks/{symbol}/warnings", symbol)
					.headers(this::authorize)
					.retrieve()
					.body(MAP_TYPE));
			List<String> warnings = new ArrayList<>();
			for (Map<String, Object> item : extractList(body, "warnings", "items", "data")) {
				String label = text(item, "message", "title", "description", "warningType", "type");
				if (StringUtils.hasText(label)) {
					warnings.add(label);
				}
			}
			return warnings;
		} catch (RuntimeException exception) {
			log.debug("Toss warnings unavailable for {}: {}", symbol, exception.getMessage());
			return List.of();
		}
	}

	public InvestorFlow fetchInvestorTrading(String symbol) {
		if (!isConfigured()) {
			return null;
		}
		try {
			Map<String, Object> body = executeGet("/api/v1/stocks/investor-trading:" + symbol, () -> restClient.get()
					.uri("/api/v1/stocks/{symbol}/investor-trading", symbol)
					.headers(this::authorize)
					.retrieve()
					.body(MAP_TYPE));
			Object result = body == null ? null : body.get("result");
			Map<String, Object> target = null;
			if (result instanceof Map<?, ?> map) {
				@SuppressWarnings("unchecked")
				Map<String, Object> casted = (Map<String, Object>) map;
				List<Map<String, Object>> inner = extractList(body, "items", "investorTrading", "rows", "data");
				target = inner.isEmpty() ? casted : inner.get(0);
			} else {
				List<Map<String, Object>> list = extractList(body, "items", "data");
				if (!list.isEmpty()) {
					target = list.get(0);
				}
			}
			if (target == null) {
				return null;
			}
			BigDecimal foreign = decimal(target, "foreignerNetBuyAmount", "foreignNetBuy", "foreigner");
			BigDecimal institution = decimal(target, "institutionNetBuyAmount", "institutionNetBuy", "institution");
			BigDecimal individual = decimal(target, "individualNetBuyAmount", "individualNetBuy", "individual");
			if (foreign == null && institution == null && individual == null) {
				return null;
			}
			return new InvestorFlow(
					parseDate(text(target, "date", "baseDate", "timestamp")),
					foreign,
					institution,
					individual);
		} catch (RuntimeException exception) {
			log.debug("Toss investor-trading unavailable for {}: {}", symbol, exception.getMessage());
			return null;
		}
	}

	/**
	 * Sector names per symbol, most specific last. Toss lists the stocks of a sector, not the sectors of a stock, so
	 * this walks down only the branches that contain one of the symbols.
	 */
	public Map<String, List<String>> fetchSectorNames(Collection<String> symbols, String marketCountry) {
		Map<String, List<String>> names = new LinkedHashMap<>();
		if (!isConfigured() || symbols.isEmpty()) {
			return names;
		}
		List<Map<String, Object>> sectors = extractList(executeGet("/api/v1/sectors", () -> restClient.get()
				.uri("/api/v1/sectors").headers(this::authorize).retrieve().body(MAP_TYPE)), "sectors");
		List<String> parents = new ArrayList<>();
		parents.add(null);
		while (!parents.isEmpty()) {
			List<String> matched = new ArrayList<>();
			for (Map<String, Object> sector : sectors) {
				if (!parents.contains(text(sector, "parentSectorId"))) {
					continue;
				}
				String id = text(sector, "sectorId");
				boolean found = false;
				for (Map<String, Object> stock : extractList(executeGet("/api/v1/sectors/stocks:" + id, () -> restClient.get()
						.uri(uri -> uri.path("/api/v1/sectors/{id}/stocks").queryParam("marketCountry", marketCountry).build(id))
						.headers(this::authorize).retrieve().body(MAP_TYPE)), "stocks")) {
					String symbol = text(stock, "symbol");
					if (symbols.contains(symbol)) {
						names.computeIfAbsent(symbol, key -> new ArrayList<>()).add(text(sector, "name"));
						found = true;
					}
				}
				if (found) {
					matched.add(id);
				}
				// The limit is five calls a second.
				pause(250);
			}
			parents = matched;
		}
		return names;
	}

	private static void pause(long millis) {
		try {
			Thread.sleep(millis);
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("중단되었습니다", exception);
		}
	}

	public boolean isKrMarketHoliday(LocalDate date) {
		LocalDate last = krLastBusinessDay(date);
		return last != null && last.isBefore(date);
	}

	/** {@code date} itself when KRX opens on it, else the business day before it. Null when Toss cannot tell. */
	public LocalDate krLastBusinessDay(LocalDate date) {
		LocalDate known = krLastBusinessDays.get(date);
		if (known != null || !isConfigured()) {
			return known;
		}
		try {
			Map<String, Object> body = executeGet("/api/v1/market-calendar/KR", () -> restClient.get()
					.uri(uri -> uri.path("/api/v1/market-calendar/KR")
							.queryParam("date", date.toString())
							.build())
					.headers(this::authorize)
					.retrieve()
					.body(MAP_TYPE));
			if (body != null && body.get("result") instanceof Map<?, ?> result
					&& result.get("today") instanceof Map<?, ?> day
					&& result.get("previousBusinessDay") instanceof Map<?, ?> previous
					&& date.equals(parseDate(Objects.toString(day.get("date"), null)))) {
				boolean open = day.get("integrated") instanceof Map<?, ?> hours && hours.get("regularMarket") != null;
				LocalDate last = open ? date : parseDate(Objects.toString(previous.get("date"), null));
				if (last != null) {
					krLastBusinessDays.put(date, last);
				}
				return last;
			}
		} catch (RuntimeException exception) {
			log.debug("Toss market-calendar check skipped: {}", exception.getMessage());
		}
		return null;
	}

	private Map<String, Object> executeGet(String label, Supplier<Map<String, Object>> call) {
		boolean tokenRetried = false;
		int rateRetries = 0;
		while (true) {
			try {
				return call.get();
			} catch (RestClientResponseException exception) {
				int status = exception.getStatusCode().value();
				if (!tokenRetried && status == HttpStatus.UNAUTHORIZED.value()) {
					invalidateToken();
					tokenRetried = true;
					continue;
				}
				if (status == HttpStatus.FORBIDDEN.value()) {
					handleForbidden();
					throw new IllegalStateException("토스 API 허용 IP 확인 필요 (HTTP 403)");
				}
				if (rateRetries < MAX_RATE_LIMIT_RETRIES && status == HttpStatus.TOO_MANY_REQUESTS.value()) {
					rateRetries++;
					sleepRetryAfter(exception, rateRetries);
					continue;
				}
				integrationStatus.record(IntegrationStatus.TOSS, true, "오류 HTTP " + status);
				throw new IllegalStateException("Toss API (%s): HTTP %d".formatted(label, status));
			}
		}
	}

	private void handleForbidden() {
		String msg = "토스 API 허용 IP 확인 필요 (403 Forbidden)";
		integrationStatus.record(IntegrationStatus.TOSS, true, msg);
		LocalDate today = LocalDate.ofInstant(clock.instant(), SEOUL);
		LocalDate prev = lastForbiddenAlertDate.get();
		if (!today.equals(prev) && lastForbiddenAlertDate.compareAndSet(prev, today) && discordSender != null && discordSender.isConfigured()) {
			discordSender.send(new DiscordEmbedMessage(
					EventType.SYSTEM_ERROR,
					null,
					null,
					"⚠️ 토스증권 Open API 허용 IP 확인 필요 (403)",
					"홈서버 공인 IP가 변경되었거나 토스증권 WTS(설정 → Open API)에 등록되지 않았습니다. 허용 IP를 갱신해 주세요.",
					DiscordNotificationSender.COLOR_WARNING_AMBER,
					List.of()), false);
		}
	}

	private void sleepRetryAfter(RestClientResponseException exception, int attempt) {
		long millis = backoffMillis * attempt;
		if (exception.getResponseHeaders() != null) {
			String retryAfter = exception.getResponseHeaders().getFirst(HttpHeaders.RETRY_AFTER);
			if (StringUtils.hasText(retryAfter)) {
				try {
					millis = Math.min(3000L, Long.parseLong(retryAfter.trim()) * 1000L);
				} catch (NumberFormatException ignored) {
				}
			}
		}
		if (millis <= 0) {
			return;
		}
		try {
			Thread.sleep(millis);
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
		}
	}

	private void authorize(HttpHeaders headers) {
		headers.setBearerAuth(token());
	}

	private synchronized String token() {
		Instant now = clock.instant();
		if (isUsable(cachedToken, now)) {
			return cachedToken.accessToken();
		}
		try {
			Optional<CachedToken> stored = tokenStore.find(PROVIDER_ID);
			if (stored.isPresent() && isUsable(stored.get(), now)) {
				cachedToken = stored.get();
				return cachedToken.accessToken();
			}
		} catch (RuntimeException exception) {
			log.warn("Failed to read cached Toss token: {}", exception.getMessage());
		}

		MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
		form.add("grant_type", "client_credentials");
		form.add("client_id", properties.clientId());
		form.add("client_secret", properties.clientSecret());

		TokenResponse response = restClient.post()
				.uri("/oauth2/token")
				.contentType(MediaType.APPLICATION_FORM_URLENCODED)
				.body(form)
				.retrieve()
				.body(TokenResponse.class);
		if (response == null || !StringUtils.hasText(response.accessToken())) {
			throw new IllegalStateException("Toss OAuth token response was empty");
		}
		long expiresIn = response.expiresIn() == null ? 86400L : response.expiresIn();
		CachedToken fresh = new CachedToken(keyFingerprint, response.accessToken(), now.plusSeconds(expiresIn));
		cachedToken = fresh;
		try {
			tokenStore.save(PROVIDER_ID, fresh);
		} catch (RuntimeException exception) {
			log.warn("Failed to persist Toss token: {}", exception.getMessage());
		}
		return fresh.accessToken();
	}

	private synchronized void invalidateToken() {
		cachedToken = null;
		try {
			tokenStore.delete(PROVIDER_ID);
		} catch (RuntimeException exception) {
			log.warn("Failed to delete cached Toss token: {}", exception.getMessage());
		}
	}

	private boolean isUsable(CachedToken candidate, Instant now) {
		return candidate != null
				&& keyFingerprint.equals(candidate.keyFingerprint())
				&& StringUtils.hasText(candidate.accessToken())
				&& candidate.expiresAt() != null
				&& now.isBefore(candidate.expiresAt().minus(TOKEN_REFRESH_MARGIN));
	}

	@SuppressWarnings("unchecked")
	static List<Map<String, Object>> extractList(Map<String, Object> envelope, String... candidateKeys) {
		if (envelope == null) {
			return List.of();
		}
		Object root = envelope.containsKey("result") ? envelope.get("result") : envelope;
		if (root instanceof List<?> list) {
			return list.stream().filter(Map.class::isInstance).map(item -> (Map<String, Object>) item).toList();
		}
		if (root instanceof Map<?, ?> map) {
			for (String key : candidateKeys) {
				Object nested = map.get(key);
				if (nested instanceof List<?> list) {
					return list.stream().filter(Map.class::isInstance).map(item -> (Map<String, Object>) item).toList();
				}
			}
			if (!map.isEmpty() && candidateKeys.length > 0 && (map.containsKey("date") || map.containsKey("symbol"))) {
				return List.of((Map<String, Object>) map);
			}
		}
		return List.of();
	}

	private static String text(Map<String, Object> map, String... keys) {
		for (String key : keys) {
			Object v = map.get(key);
			if (v != null) {
				String s = v.toString().trim();
				if (!s.isEmpty()) {
					return s;
				}
			}
		}
		return null;
	}

	private static BigDecimal decimal(Map<String, Object> map, String... keys) {
		String raw = text(map, keys);
		if (raw == null) {
			return null;
		}
		try {
			return new BigDecimal(raw.replace(",", ""));
		} catch (NumberFormatException ignored) {
			return null;
		}
	}

	private static BigDecimal decimalOrDefault(Map<String, Object> map, BigDecimal fallback, String... keys) {
		BigDecimal parsed = decimal(map, keys);
		return parsed == null ? fallback : parsed;
	}

	private static LocalDate parseDate(String raw) {
		if (!StringUtils.hasText(raw)) {
			return null;
		}
		String trimmed = raw.trim();
		try {
			if (trimmed.length() == 8 && trimmed.chars().allMatch(Character::isDigit)) {
				return LocalDate.of(
						Integer.parseInt(trimmed.substring(0, 4)),
						Integer.parseInt(trimmed.substring(4, 6)),
						Integer.parseInt(trimmed.substring(6, 8)));
			}
			if (trimmed.length() >= 10 && trimmed.charAt(4) == '-') {
				if (trimmed.contains("T")) {
					return OffsetDateTime.parse(trimmed).atZoneSameInstant(SEOUL).toLocalDate();
				}
				return LocalDate.parse(trimmed.substring(0, 10));
			}
		} catch (RuntimeException ignored) {
			try {
				return LocalDate.parse(trimmed.substring(0, Math.min(10, trimmed.length())));
			} catch (RuntimeException ignored2) {
				return null;
			}
		}
		return null;
	}

	private static SimpleClientHttpRequestFactory timeouts(Duration timeout) {
		SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(timeout);
		factory.setReadTimeout(timeout);
		return factory;
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record TokenResponse(@JsonProperty("access_token") String accessToken, @JsonProperty("expires_in") Long expiresIn) {
	}

	public record TossStockMeta(String symbol, String name, String currency, String market) {
	}

	public record InvestorFlow(LocalDate date, BigDecimal foreignerNetBuy, BigDecimal institutionNetBuy, BigDecimal individualNetBuy) {
	}
}
