package com.myhome.backend.domain.portfolio.client;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.myhome.backend.domain.portfolio.client.KisTokenStore.CachedToken;
import com.myhome.backend.domain.portfolio.config.PortfolioProperties;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriBuilder;

/**
 * Korea Investment & Securities Open API, QUOTES ONLY.
 * The real-account app key can also place orders: this class deliberately has no order or balance calls.
 * Keys and tokens travel in headers only and are never logged.
 * Access tokens are cached in memory backed by PostgreSQL so container restarts reuse valid tokens,
 * and expired/invalid token responses trigger at most one transparent reissue and retry.
 */
@Slf4j
@Component
public class KisClient {

	static final String PROVIDER_ID = "KIS";
	private static final Duration TOKEN_REFRESH_MARGIN = Duration.ofMinutes(10);
	private static final Set<String> TOKEN_ERROR_CODES = Set.of("EGW00123", "EGW00121");
	private static final String RATE_LIMIT_ERROR_CODE = "EGW00201";
	private static final int MAX_RATE_LIMIT_RETRIES = 2;
	private static final long DEFAULT_RATE_LIMIT_BACKOFF_MILLIS = 600L;
	private static final Pattern JSON_MSG_CD = Pattern.compile("\"msg_cd\"\\s*:\\s*\"([^\"]+)\"");
	private static final Pattern JSON_MSG1 = Pattern.compile("\"msg1\"\\s*:\\s*\"([^\"]+)\"");
	private static final DateTimeFormatter KIS_DATE = DateTimeFormatter.BASIC_ISO_DATE;
	private static final Map<Market, String> OVERSEAS_EXCHANGE = Map.of(
			Market.NASDAQ, "NAS",
			Market.NYSE, "NYS",
			Market.AMEX, "AMS");
	private static final List<String> NOISY_KR_NAME_TOKENS = List.of(
			"스팩", "인버스", "레버리지", "2X", "ETN", "선물",
			"KODEX", "TIGER", "KBSTAR", "RISE", "ACE", "SOL", "PLUS", "HANARO", "ARIRANG", "KOSEF", "KOACT", "TIMEFOLIO");
	private static final Set<String> NOISY_US_SYMBOLS = Set.of(
			"TQQQ", "SQQQ", "SOXL", "SOXS", "TSLL", "TSLQ", "NVDL", "NVDD", "CONL", "MSTU", "MSTX", "AMDL",
			"UVXY", "SVIX", "LABU", "LABD", "SPY", "QQQ", "IVV", "VOO", "IWM", "DIA", "TLT", "SOXX", "SMH");
	private static final List<String> NOISY_US_NAME_TOKENS = List.of(
			"2X", "3X", "1.5X", "ULTRA", "INVERSE", "SHORT", "LEVERAGED", "DIREXION", "PROSHARES", "GRANITESHARES", "YIELDMAX", "ETF");

	private final PortfolioProperties.Kis properties;
	private final RestClient restClient;
	private final KisTokenStore tokenStore;
	private final Clock clock;
	private final long rateLimitBackoffMillis;
	private final String keyFingerprint;
	private CachedToken cachedToken;

	@Autowired
	public KisClient(PortfolioProperties properties, KisTokenStore tokenStore) {
		this(properties.kis(), RestClient.builder()
				.baseUrl(properties.kis().baseUrl())
				.requestFactory(timeouts(properties.effectiveRequestTimeout()))
				.build(), tokenStore, Clock.systemUTC(), DEFAULT_RATE_LIMIT_BACKOFF_MILLIS);
	}

	KisClient(PortfolioProperties.Kis properties, RestClient restClient) {
		this(properties, restClient, new InMemoryKisTokenStore(), Clock.systemUTC(), 0L);
	}

	KisClient(PortfolioProperties.Kis properties, RestClient restClient, KisTokenStore tokenStore, Clock clock) {
		this(properties, restClient, tokenStore, clock, 0L);
	}

	KisClient(
			PortfolioProperties.Kis properties,
			RestClient restClient,
			KisTokenStore tokenStore,
			Clock clock,
			long rateLimitBackoffMillis
	) {
		this.properties = properties;
		this.restClient = restClient;
		this.tokenStore = tokenStore;
		this.clock = clock;
		this.rateLimitBackoffMillis = rateLimitBackoffMillis;
		this.keyFingerprint = fingerprint(properties.baseUrl(), properties.appKey());
	}

	public boolean isConfigured() {
		return properties.configured();
	}

	public record KisQuote(BigDecimal price, BigDecimal dailyChangePct) {
	}

	/** A figure is null when KIS has none, such as the PER of a fund or of a company that lost money. */
	public record KisValuation(BigDecimal per, BigDecimal pbr, BigDecimal high52w, BigDecimal low52w) {
	}

	/** Open, high and low are null when KIS leaves them out. */
	public record KisDailyPrice(LocalDate date, BigDecimal closePrice, BigDecimal open, BigDecimal high, BigDecimal low) {
		public KisDailyPrice(LocalDate date, BigDecimal closePrice) {
			this(date, closePrice, null, null, null);
		}
	}

	public record KisRankedStock(
			String symbol,
			String name,
			Market market,
			BigDecimal price,
			BigDecimal dailyChangePct,
			BigDecimal tradingValue
	) {
	}

	/** Current (or, after the close, closing) price of a KRX stock or ETF. */
	public BigDecimal fetchDomesticPrice(String symbol) {
		return fetchDomesticQuote(symbol).price();
	}

	public KisQuote fetchDomesticQuote(String symbol) {
		return executeWithTokenRetry(symbol, "stck_prpr", "prdy_ctrt", () -> domesticPrice(symbol));
	}

	private QuoteResponse domesticPrice(String symbol) {
		return restClient.get()
				.uri(uri -> uri.path("/uapi/domestic-stock/v1/quotations/inquire-price")
						.queryParam("FID_COND_MRKT_DIV_CODE", "J")
						.queryParam("FID_INPUT_ISCD", symbol)
						.build())
				.headers(headers -> authorize(headers, "FHKST01010100"))
				.retrieve()
				.body(QuoteResponse.class);
	}

	/** PER, PBR and the 52-week price range. */
	public KisValuation fetchValuation(Market market, String symbol) {
		if (market == Market.KRX) {
			QuoteResponse response = callWithTokenRetry(symbol, () -> domesticPrice(symbol));
			priceFrom(response, "stck_prpr", symbol);
			return valuationFrom(response.output(), "per", "pbr", "w52_hgpr", "w52_lwpr");
		}
		String exchange = OVERSEAS_EXCHANGE.get(market);
		if (exchange == null) {
			throw new IllegalArgumentException("Not an overseas market: " + market);
		}
		QuoteResponse response = callWithTokenRetry(symbol, () -> restClient.get()
				.uri(uri -> uri.path("/uapi/overseas-price/v1/quotations/price-detail")
						.queryParam("AUTH", "")
						.queryParam("EXCD", exchange)
						.queryParam("SYMB", symbol)
						.build())
				.headers(headers -> authorize(headers, "HHDFS76200200"))
				.retrieve()
				.body(QuoteResponse.class));
		priceFrom(response, "last", symbol);
		return valuationFrom(response.output(), "perx", "pbrx", "h52p", "l52p");
	}

	private static KisValuation valuationFrom(Map<String, Object> output, String per, String pbr, String high, String low) {
		return new KisValuation(positive(output, per), positive(output, pbr), positive(output, high), positive(output, low));
	}

	private static BigDecimal positive(Map<String, Object> output, String key) {
		BigDecimal value = decField(output, key);
		return value == null || value.signum() <= 0 ? null : value;
	}

	/** Last price of a US-listed stock or ETF; after the US close this is the closing price. */
	public BigDecimal fetchOverseasPrice(Market market, String symbol) {
		return fetchOverseasQuote(market, symbol).price();
	}

	public KisQuote fetchOverseasQuote(Market market, String symbol) {
		String exchange = OVERSEAS_EXCHANGE.get(market);
		if (exchange == null) {
			throw new IllegalArgumentException("Not an overseas market: " + market);
		}
		return executeWithTokenRetry(symbol, "last", "rate", () -> restClient.get()
				.uri(uri -> uri.path("/uapi/overseas-price/v1/quotations/price")
						.queryParam("AUTH", "")
						.queryParam("EXCD", exchange)
						.queryParam("SYMB", symbol)
						.build())
				.headers(headers -> authorize(headers, "HHDFS00000300"))
				.retrieve()
				.body(QuoteResponse.class));
	}

	/** Current level of a Korean index itself, not of an ETF that follows it: 0001 is KOSPI, 1001 KOSDAQ. */
	public KisQuote fetchDomesticIndex(String code) {
		return executeWithTokenRetry(code, "bstp_nmix_prpr", "bstp_nmix_prdy_ctrt", () -> restClient.get()
				.uri(uri -> uri.path("/uapi/domestic-stock/v1/quotations/inquire-index-price")
						.queryParam("FID_COND_MRKT_DIV_CODE", "U")
						.queryParam("FID_INPUT_ISCD", code)
						.build())
				.headers(headers -> authorize(headers, "FHPUP02100000"))
				.retrieve()
				.body(QuoteResponse.class));
	}

	/** Current level of an overseas index: COMP is NASDAQ Composite, SPX S&P 500, .DJI Dow Jones. */
	public KisQuote fetchOverseasIndex(String code) {
		return fetchIndexOrFx("N", code);
	}

	/** Won per US dollar. */
	public KisQuote fetchWonPerDollar() {
		return fetchIndexOrFx("X", "FX@KRW");
	}

	private KisQuote fetchIndexOrFx(String division, String code) {
		// The dates only choose the daily rows, which are not read; the current value comes with any range.
		LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Seoul"));
		return executeWithTokenRetry(code, "ovrs_nmix_prpr", "prdy_ctrt", () -> restClient.get()
				.uri(uri -> uri.path("/uapi/overseas-price/v1/quotations/inquire-daily-chartprice")
						.queryParam("FID_COND_MRKT_DIV_CODE", division)
						.queryParam("FID_INPUT_ISCD", code)
						.queryParam("FID_INPUT_DATE_1", today.minusDays(7).format(KIS_DATE))
						.queryParam("FID_INPUT_DATE_2", today.format(KIS_DATE))
						.queryParam("FID_PERIOD_DIV_CODE", "D")
						.build())
				.headers(headers -> authorize(headers, "FHKST03030100"))
				.retrieve()
				.body(QuoteResponse.class));
	}

	/** Daily closing prices of a KRX stock or ETF in [from, to] (inclusive). Used to backfill missed trading days. */
	public List<KisDailyPrice> fetchDomesticDailyPrices(String symbol, LocalDate from, LocalDate to) {
		return executeDailyWithTokenRetry(symbol, "stck_bsop_date", "stck_clpr", from, to, () -> restClient.get()
				.uri(uri -> uri.path("/uapi/domestic-stock/v1/quotations/inquire-daily-itemchartprice")
						.queryParam("FID_COND_MRKT_DIV_CODE", "J")
						.queryParam("FID_INPUT_ISCD", symbol)
						.queryParam("FID_INPUT_DATE_1", from.format(KIS_DATE))
						.queryParam("FID_INPUT_DATE_2", to.format(KIS_DATE))
						.queryParam("FID_PERIOD_DIV_CODE", "D")
						.queryParam("FID_ORG_ADJ_PRC", "0")
						.build())
				.headers(headers -> authorize(headers, "FHKST03010100"))
				.retrieve()
				.body(DailyChartResponse.class));
	}

	/** Daily closing prices of a US-listed stock or ETF in [from, to] (inclusive). Used to backfill missed trading days. */
	public List<KisDailyPrice> fetchOverseasDailyPrices(Market market, String symbol, LocalDate from, LocalDate to) {
		String exchange = OVERSEAS_EXCHANGE.get(market);
		if (exchange == null) {
			throw new IllegalArgumentException("Not an overseas market: " + market);
		}
		return executeDailyWithTokenRetry(symbol, "xymd", "clos", from, to, () -> restClient.get()
				.uri(uri -> uri.path("/uapi/overseas-price/v1/quotations/dailyprice")
						.queryParam("AUTH", "")
						.queryParam("EXCD", exchange)
						.queryParam("SYMB", symbol)
						.queryParam("GUBN", "0")
						.queryParam("BYMD", to.format(KIS_DATE))
						.queryParam("MODP", "1")
						.build())
				.headers(headers -> authorize(headers, "HHDFS76240000"))
				.retrieve()
				.body(DailyChartResponse.class));
	}

	/**
	 * Top-traded KRX individual stocks ordered by trading value (거래대금순), filtering out penny stocks (< 5,000 KRW),
	 * SPACs, leveraged/inverse products, and index ETFs.
	 */
	public List<KisRankedStock> fetchDomesticTopTraded(int limit) {
		int safeLimit = Math.max(1, Math.min(20, limit));
		List<Map<String, Object>> rows = executeRankingWithTokenRetry("KRX-TopTraded", () -> {
			DomesticRankResponse body = restClient.get()
					.uri(uri -> uri.path("/uapi/domestic-stock/v1/quotations/volume-rank")
							.queryParam("FID_COND_MRKT_DIV_CODE", "J")
							.queryParam("FID_COND_SCR_DIV_CODE", "20171")
							.queryParam("FID_INPUT_ISCD", "0000")
							.queryParam("FID_DIV_CLS_CODE", "0")
							.queryParam("FID_BLNG_CLS_CODE", "3")
							.queryParam("FID_TRGT_CLS_CODE", "111111111")
							.queryParam("FID_TRGT_EXLS_CLS_CODE", "0000000000")
							.queryParam("FID_INPUT_PRICE_1", "5000")
							.queryParam("FID_INPUT_PRICE_2", "0")
							.queryParam("FID_VOL_CNT", "0")
							.queryParam("FID_INPUT_DATE_1", "")
							.build())
					.headers(headers -> authorize(headers, "FHPST01710000"))
					.retrieve()
					.body(DomesticRankResponse.class);
			return body == null ? null : new RankingEnvelope(body.rtCd(), body.msgCd(), body.msg1(), body.output());
		});
		return parseDomesticRankedStocks(rows, safeLimit);
	}

	/**
	 * Top-traded US individual stocks on the given exchange (NASDAQ / NYSE) ordered by trading value,
	 * filtering out < $10 penny stocks and leveraged/inverse/index ETFs.
	 */
	public List<KisRankedStock> fetchOverseasTopTraded(Market market, int limit) {
		String exchange = OVERSEAS_EXCHANGE.get(market);
		if (exchange == null) {
			throw new IllegalArgumentException("Not an overseas market: " + market);
		}
		int safeLimit = Math.max(1, Math.min(20, limit));
		List<Map<String, Object>> rows = executeRankingWithTokenRetry("US-TopTraded-" + exchange, () -> {
			DailyChartResponse body = restClient.get()
					.uri(uri -> uri.path("/uapi/overseas-stock/v1/ranking/trade-pbmn")
							.queryParam("KEYB", "")
							.queryParam("AUTH", "")
							.queryParam("EXCD", exchange)
							.queryParam("NDAY", "0")
							.queryParam("PRC1", "10")
							.queryParam("PRC2", "")
							.queryParam("VOL_RANG", "0")
							.build())
					.headers(headers -> authorize(headers, "HHDFS76320010"))
					.retrieve()
					.body(DailyChartResponse.class);
			return body == null ? null : new RankingEnvelope(body.rtCd(), body.msgCd(), body.msg1(), body.output2());
		});
		return parseOverseasRankedStocks(rows, market, safeLimit);
	}

	/** A dividend, meeting, split or the like. Title is Korean, as the broker words it. */
	public record KisCorporateEvent(boolean dividend, String title, LocalDate date, String note) {
	}

	/** Dividends, splits and other rights of a US-listed stock or ETF, about three months ahead. */
	public List<KisCorporateEvent> fetchOverseasCorporateEvents(String symbol, LocalDate from, LocalDate to) {
		List<Map<String, Object>> rows = fetchOutput1("rights " + symbol, "HHDFS78330900",
				uri -> uri.path("/uapi/overseas-price/v1/quotations/rights-by-ice")
						.queryParam("NCOD", "US")
						.queryParam("SYMB", symbol)
						.queryParam("ST_YMD", from.format(KIS_DATE))
						.queryParam("ED_YMD", to.format(KIS_DATE)).build());
		List<KisCorporateEvent> events = new ArrayList<>();
		for (Map<String, Object> row : rows) {
			String title = rowText(row, "ca_title");
			LocalDate exDividend = rowDate(row, "div_lock_dt");
			if (exDividend != null) {
				LocalDate paid = rowDate(row, "pay_dt");
				events.add(new KisCorporateEvent(true, "배당락일", exDividend, paid == null ? null : "지급일 " + paid));
				continue;
			}
			Stream.of("lock_dt", "effective_dt", "validity_dt", "delist_dt", "record_dt")
					.map(key -> rowDate(row, key)).filter(Objects::nonNull).findFirst()
					.ifPresent(date -> events.add(new KisCorporateEvent(false, title.isEmpty() ? "주주 권리 변동" : title, date, null)));
		}
		return events;
	}

	/** Dividend record dates and shareholder meetings of a KRX stock. */
	public List<KisCorporateEvent> fetchDomesticCorporateEvents(String symbol, LocalDate from, LocalDate to) {
		List<KisCorporateEvent> events = new ArrayList<>();
		for (Map<String, Object> row : fetchOutput1("dividend " + symbol, "HHKDB669102C0",
				uri -> uri.path("/uapi/domestic-stock/v1/ksdinfo/dividend")
						.queryParam("CTS", "").queryParam("GB1", "0")
						.queryParam("F_DT", from.format(KIS_DATE)).queryParam("T_DT", to.format(KIS_DATE))
						.queryParam("SHT_CD", symbol).queryParam("HIGH_GB", "").build())) {
			LocalDate date = rowDate(row, "record_date");
			if (date != null) {
				BigDecimal amount = decField(row, "per_sto_divi_amt");
				LocalDate paid = rowDate(row, "divi_pay_dt");
				events.add(new KisCorporateEvent(true, "배당 기준일", date, Stream.of(
								amount == null || amount.signum() <= 0 ? null : "주당 " + amount.stripTrailingZeros().toPlainString() + "원",
								paid == null ? null : "지급일 " + paid)
						.filter(Objects::nonNull).collect(Collectors.joining(", "))));
			}
		}
		for (Map<String, Object> row : fetchOutput1("meeting " + symbol, "HHKDB669111C0",
				uri -> uri.path("/uapi/domestic-stock/v1/ksdinfo/sharehld-meet")
						.queryParam("CTS", "")
						.queryParam("F_DT", from.format(KIS_DATE)).queryParam("T_DT", to.format(KIS_DATE))
						.queryParam("SHT_CD", symbol).build())) {
			LocalDate date = rowDate(row, "gen_meet_dt");
			if (date != null) {
				events.add(new KisCorporateEvent(false, "주주총회", date, rowText(row, "agenda")));
			}
		}
		return events;
	}

	private List<Map<String, Object>> fetchOutput1(String label, String trId, Function<UriBuilder, URI> uri) {
		return executeRankingWithTokenRetry(label, () -> {
			Output1Response body = restClient.get()
					.uri(uri)
					.headers(headers -> authorize(headers, trId))
					.retrieve()
					.body(Output1Response.class);
			return body == null ? null : new RankingEnvelope(body.rtCd(), body.msgCd(), body.msg1(), body.output1());
		});
	}

	private static String rowText(Map<String, Object> row, String key) {
		return row.get(key) == null ? "" : row.get(key).toString().trim();
	}

	/** The broker writes 20270115, 2027/01/15 or an empty or all-zero value. */
	static LocalDate rowDate(Map<String, Object> row, String key) {
		String digits = rowText(row, key).replaceAll("\\D", "");
		try {
			return digits.length() < 8 ? null : LocalDate.parse(digits.substring(0, 8), KIS_DATE);
		} catch (DateTimeException exception) {
			return null;
		}
	}

	private List<Map<String, Object>> executeRankingWithTokenRetry(String label, Supplier<RankingEnvelope> call) {
		boolean tokenRetried = false;
		int rateLimitRetries = 0;
		while (true) {
			try {
				RankingEnvelope response = call.get();
				if (!tokenRetried && isTokenExpired(response == null ? null : response.rtCd(), response == null ? null : response.msgCd())) {
					log.info("KIS token expired/invalid ({}); reissuing once.", response.msgCd());
					invalidateToken();
					tokenRetried = true;
					continue;
				}
				if (rateLimitRetries < MAX_RATE_LIMIT_RETRIES
						&& isRateLimited(response == null ? null : response.rtCd(), response == null ? null : response.msgCd())) {
					rateLimitRetries++;
					backoff(rateLimitRetries);
					continue;
				}
				if (response == null) {
					throw new IllegalStateException("KIS %s: empty ranking response".formatted(label));
				}
				if (!"0".equals(response.rtCd())) {
					throw new IllegalStateException("KIS %s: %s".formatted(label, response.msg1()));
				}
				return response.rows() == null ? List.of() : response.rows();
			} catch (RestClientResponseException exception) {
				KisError error = parseError(exception);
				if (!tokenRetried && isTokenExpiredError(exception, error)) {
					invalidateToken();
					tokenRetried = true;
					continue;
				}
				if (rateLimitRetries < MAX_RATE_LIMIT_RETRIES && isRateLimitedError(exception, error)) {
					rateLimitRetries++;
					backoff(rateLimitRetries);
					continue;
				}
				throw new IllegalStateException(formatHttpError(label, exception.getStatusCode().value(), error));
			}
		}
	}

	private List<KisDailyPrice> executeDailyWithTokenRetry(
			String symbol,
			String dateField,
			String closeField,
			LocalDate from,
			LocalDate to,
			Supplier<DailyChartResponse> call
	) {
		boolean tokenRetried = false;
		int rateLimitRetries = 0;
		while (true) {
			try {
				DailyChartResponse response = call.get();
				if (!tokenRetried && isTokenExpired(response == null ? null : response.rtCd(), response == null ? null : response.msgCd())) {
					log.info("KIS token expired/invalid ({}); reissuing once.", response.msgCd());
					invalidateToken();
					tokenRetried = true;
					continue;
				}
				if (rateLimitRetries < MAX_RATE_LIMIT_RETRIES
						&& isRateLimited(response == null ? null : response.rtCd(), response == null ? null : response.msgCd())) {
					rateLimitRetries++;
					log.info("KIS rate limited ({}) for {} daily chart; backing off (attempt {}/{}).",
							response.msgCd(), symbol, rateLimitRetries, MAX_RATE_LIMIT_RETRIES);
					backoff(rateLimitRetries);
					continue;
				}
				return dailyPricesFrom(response, dateField, closeField, from, to, symbol);
			} catch (RestClientResponseException exception) {
				KisError error = parseError(exception);
				if (!tokenRetried && isTokenExpiredError(exception, error)) {
					log.info("KIS returned HTTP {} for token error ({}); reissuing once.",
							exception.getStatusCode().value(), error.msgCd());
					invalidateToken();
					tokenRetried = true;
					continue;
				}
				if (rateLimitRetries < MAX_RATE_LIMIT_RETRIES && isRateLimitedError(exception, error)) {
					rateLimitRetries++;
					log.info("KIS rate limited (HTTP {}, {}) for {} daily chart; backing off (attempt {}/{}).",
							exception.getStatusCode().value(), error.msgCd(), symbol, rateLimitRetries, MAX_RATE_LIMIT_RETRIES);
					backoff(rateLimitRetries);
					continue;
				}
				throw new IllegalStateException(formatHttpError(symbol, exception.getStatusCode().value(), error));
			}
		}
	}

	private KisQuote executeWithTokenRetry(
			String symbol, String priceField, String rateField, Supplier<QuoteResponse> call) {
		QuoteResponse response = callWithTokenRetry(symbol, call);
		return new KisQuote(priceFrom(response, priceField, symbol), optionalDecimalFrom(response, rateField));
	}

	private QuoteResponse callWithTokenRetry(String symbol, Supplier<QuoteResponse> call) {
		boolean tokenRetried = false;
		int rateLimitRetries = 0;
		while (true) {
			try {
				QuoteResponse response = call.get();
				if (!tokenRetried && isTokenExpiredResponse(response)) {
					log.info("KIS token expired/invalid ({}); reissuing once.", response.msgCd());
					invalidateToken();
					tokenRetried = true;
					continue;
				}
				if (rateLimitRetries < MAX_RATE_LIMIT_RETRIES && isRateLimitedResponse(response)) {
					rateLimitRetries++;
					log.info("KIS rate limited ({}) for {}; backing off (attempt {}/{}).",
							response.msgCd(), symbol, rateLimitRetries, MAX_RATE_LIMIT_RETRIES);
					backoff(rateLimitRetries);
					continue;
				}
				return response;
			} catch (RestClientResponseException exception) {
				KisError error = parseError(exception);
				if (!tokenRetried && isTokenExpiredError(exception, error)) {
					log.info("KIS returned HTTP {} for token error ({}); reissuing once.",
							exception.getStatusCode().value(), error.msgCd());
					invalidateToken();
					tokenRetried = true;
					continue;
				}
				if (rateLimitRetries < MAX_RATE_LIMIT_RETRIES && isRateLimitedError(exception, error)) {
					rateLimitRetries++;
					log.info("KIS rate limited (HTTP {}, {}) for {}; backing off (attempt {}/{}).",
							exception.getStatusCode().value(), error.msgCd(), symbol, rateLimitRetries, MAX_RATE_LIMIT_RETRIES);
					backoff(rateLimitRetries);
					continue;
				}
				throw new IllegalStateException(formatHttpError(symbol, exception.getStatusCode().value(), error));
			}
		}
	}

	private void authorize(HttpHeaders headers, String trId) {
		headers.setBearerAuth(token());
		headers.set("appkey", properties.appKey());
		headers.set("appsecret", properties.appSecret());
		headers.set("tr_id", trId);
		headers.set("custtype", "P");
	}

	/** Two-tier cache (memory -> DB -> OAuth2 reissue). Reissued only near expiry (KIS limits to 1/min). */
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
			log.warn("Failed to read cached KIS token from store; falling back to fresh issuance: {}", exception.getMessage());
		}

		TokenResponse response = restClient.post()
				.uri("/oauth2/tokenP")
				.contentType(MediaType.APPLICATION_JSON)
				.body(Map.of(
						"grant_type", "client_credentials",
						"appkey", properties.appKey(),
						"appsecret", properties.appSecret()))
				.retrieve()
				.body(TokenResponse.class);
		if (response == null || !StringUtils.hasText(response.accessToken())) {
			throw new IllegalStateException("KIS token response was empty");
		}
		long expiresIn = response.expiresIn() == null ? 3600L : response.expiresIn();
		CachedToken fresh = new CachedToken(keyFingerprint, response.accessToken(), now.plusSeconds(expiresIn));
		cachedToken = fresh;
		try {
			tokenStore.save(PROVIDER_ID, fresh);
		} catch (RuntimeException exception) {
			log.warn("Failed to persist KIS token to store (continuing with in-memory token): {}", exception.getMessage());
		}
		return fresh.accessToken();
	}

	private synchronized void invalidateToken() {
		cachedToken = null;
		try {
			tokenStore.delete(PROVIDER_ID);
		} catch (RuntimeException exception) {
			log.warn("Failed to clear persisted KIS token: {}", exception.getMessage());
		}
	}

	private boolean isUsable(CachedToken candidate, Instant now) {
		return candidate != null
				&& keyFingerprint.equals(candidate.keyFingerprint())
				&& StringUtils.hasText(candidate.accessToken())
				&& candidate.expiresAt() != null
				&& now.isBefore(candidate.expiresAt().minus(TOKEN_REFRESH_MARGIN));
	}

	private static boolean isTokenExpiredResponse(QuoteResponse response) {
		return response != null && isTokenExpired(response.rtCd(), response.msgCd());
	}

	private static boolean isRateLimitedResponse(QuoteResponse response) {
		return response != null && isRateLimited(response.rtCd(), response.msgCd());
	}

	private static boolean isTokenExpired(String rtCd, String msgCd) {
		return !"0".equals(rtCd) && msgCd != null && TOKEN_ERROR_CODES.contains(msgCd);
	}

	private static boolean isRateLimited(String rtCd, String msgCd) {
		return !"0".equals(rtCd) && RATE_LIMIT_ERROR_CODE.equals(msgCd);
	}

	private static boolean isTokenExpiredError(RestClientResponseException exception, KisError error) {
		if (exception.getStatusCode().value() == HttpStatus.UNAUTHORIZED.value()) {
			return true;
		}
		return error.msgCd() != null && TOKEN_ERROR_CODES.contains(error.msgCd());
	}

	private static boolean isRateLimitedError(RestClientResponseException exception, KisError error) {
		if (exception.getStatusCode().value() == HttpStatus.TOO_MANY_REQUESTS.value()) {
			return true;
		}
		return RATE_LIMIT_ERROR_CODE.equals(error.msgCd());
	}

	private void backoff(int attempt) {
		if (rateLimitBackoffMillis <= 0) {
			return;
		}
		try {
			Thread.sleep(rateLimitBackoffMillis * attempt);
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
		}
	}

	private static KisError parseError(RestClientResponseException exception) {
		try {
			QuoteResponse parsed = exception.getResponseBodyAs(QuoteResponse.class);
			if (parsed != null && (StringUtils.hasText(parsed.msgCd()) || StringUtils.hasText(parsed.msg1()))) {
				return new KisError(parsed.msgCd(), parsed.msg1());
			}
		} catch (RuntimeException ignored) {
			// Fall back to lightweight regex extraction below when no converter is bound.
		}
		String body = exception.getResponseBodyAsString();
		if (!StringUtils.hasText(body)) {
			return new KisError(null, null);
		}
		return new KisError(firstGroup(JSON_MSG_CD, body), firstGroup(JSON_MSG1, body));
	}

	private static String firstGroup(Pattern pattern, String text) {
		Matcher matcher = pattern.matcher(text);
		return matcher.find() ? matcher.group(1) : null;
	}

	private static String formatHttpError(String symbol, int status, KisError error) {
		if (StringUtils.hasText(error.msgCd()) && StringUtils.hasText(error.msg1())) {
			return "KIS %s: HTTP %d (%s - %s)".formatted(symbol, status, error.msgCd(), error.msg1());
		}
		if (StringUtils.hasText(error.msg1())) {
			return "KIS %s: HTTP %d (%s)".formatted(symbol, status, error.msg1());
		}
		if (StringUtils.hasText(error.msgCd())) {
			return "KIS %s: HTTP %d (%s)".formatted(symbol, status, error.msgCd());
		}
		return "KIS %s: HTTP %d".formatted(symbol, status);
	}

	private record KisError(String msgCd, String msg1) {
	}

	static BigDecimal priceFrom(QuoteResponse response, String field, String symbol) {
		if (response == null) {
			throw new IllegalStateException("KIS %s: empty response".formatted(symbol));
		}
		if (!"0".equals(response.rtCd())) {
			throw new IllegalStateException("KIS %s: %s".formatted(symbol, response.msg1()));
		}
		Object value = response.output() == null ? null : response.output().get(field);
		String text = value == null ? "" : value.toString().replace(",", "").trim();
		if (text.isEmpty()) {
			throw new IllegalStateException("KIS %s: no %s in response".formatted(symbol, field));
		}
		BigDecimal price = new BigDecimal(text);
		if (price.signum() <= 0) {
			throw new IllegalStateException("KIS %s: no trade price (%s)".formatted(symbol, text));
		}
		return price;
	}

	static BigDecimal optionalDecimalFrom(QuoteResponse response, String field) {
		if (response == null || response.output() == null || field == null) {
			return null;
		}
		Object value = response.output().get(field);
		String text = value == null ? "" : value.toString().replace(",", "").replace("+", "").trim();
		if (text.isEmpty()) {
			return null;
		}
		try {
			return new BigDecimal(text);
		} catch (NumberFormatException ignored) {
			return null;
		}
	}

	static String fingerprint(String baseUrl, String appKey) {
		String raw = (baseUrl == null ? "" : baseUrl.trim()) + ":" + (appKey == null ? "" : appKey.trim());
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 unavailable", exception);
		}
	}

	private static SimpleClientHttpRequestFactory timeouts(Duration timeout) {
		SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(timeout);
		factory.setReadTimeout(timeout);
		return factory;
	}

	static List<KisDailyPrice> dailyPricesFrom(
			DailyChartResponse response,
			String dateField,
			String closeField,
			LocalDate from,
			LocalDate to,
			String symbol
	) {
		if (response == null) {
			throw new IllegalStateException("KIS %s: empty daily response".formatted(symbol));
		}
		if (!"0".equals(response.rtCd())) {
			throw new IllegalStateException("KIS %s: %s".formatted(symbol, response.msg1()));
		}
		if (response.output2() == null || response.output2().isEmpty()) {
			return List.of();
		}
		List<KisDailyPrice> result = new ArrayList<>();
		for (Map<String, Object> row : response.output2()) {
			if (row == null) {
				continue;
			}
			Object rawDate = row.get(dateField);
			Object rawClose = row.get(closeField);
			if (rawDate == null || rawClose == null) {
				continue;
			}
			String dateText = rawDate.toString().trim();
			String closeText = rawClose.toString().replace(",", "").trim();
			if (dateText.length() != 8 || closeText.isEmpty()) {
				continue;
			}
			try {
				LocalDate date = LocalDate.parse(dateText, KIS_DATE);
				if (date.isBefore(from) || date.isAfter(to)) {
					continue;
				}
				BigDecimal close = new BigDecimal(closeText);
				if (close.signum() > 0) {
					boolean domestic = row.containsKey("stck_clpr");
					result.add(new KisDailyPrice(date, close,
							decField(row, domestic ? "stck_oprc" : "open"),
							decField(row, domestic ? "stck_hgpr" : "high"),
							decField(row, domestic ? "stck_lwpr" : "low")));
				}
			} catch (DateTimeParseException | NumberFormatException ignored) {
				// skip malformed candle row
			}
		}
		result.sort(Comparator.comparing(KisDailyPrice::date));
		return result;
	}

	static List<KisRankedStock> parseDomesticRankedStocks(List<Map<String, Object>> rows, int limit) {
		if (rows == null || rows.isEmpty()) {
			return List.of();
		}
		List<KisRankedStock> result = new ArrayList<>();
		for (Map<String, Object> row : rows) {
			if (row == null) {
				continue;
			}
			String symbol = strField(row, "mksc_shrn_iscd");
			String name = strField(row, "hts_kor_isnm");
			BigDecimal price = decField(row, "stck_prpr");
			BigDecimal changePct = decField(row, "prdy_ctrt");
			BigDecimal tradingValue = decField(row, "acml_tr_pbmn");
			if (!StringUtils.hasText(symbol) || !StringUtils.hasText(name) || price == null || price.compareTo(BigDecimal.valueOf(5000)) < 0) {
				continue;
			}
			if (isNoisyDomesticRankedName(name)) {
				continue;
			}
			result.add(new KisRankedStock(
					symbol,
					name,
					Market.KRX,
					price,
					changePct,
					tradingValue == null ? BigDecimal.ZERO : tradingValue));
			if (result.size() >= limit) {
				break;
			}
		}
		return result;
	}

	static List<KisRankedStock> parseOverseasRankedStocks(List<Map<String, Object>> rows, Market market, int limit) {
		if (rows == null || rows.isEmpty()) {
			return List.of();
		}
		List<KisRankedStock> result = new ArrayList<>();
		for (Map<String, Object> row : rows) {
			if (row == null) {
				continue;
			}
			String symbol = strField(row, "symb").toUpperCase(Locale.ROOT);
			String korName = strField(row, "name");
			String engName = strField(row, "ename");
			String displayName = StringUtils.hasText(korName) ? korName : (StringUtils.hasText(engName) ? engName : symbol);
			BigDecimal price = decField(row, "last");
			BigDecimal changePct = decField(row, "rate");
			BigDecimal tradingValue = decField(row, "tamt");
			if (!StringUtils.hasText(symbol) || price == null || price.compareTo(BigDecimal.TEN) < 0) {
				continue;
			}
			if (isNoisyOverseasRankedStock(symbol, korName + " " + engName)) {
				continue;
			}
			result.add(new KisRankedStock(
					symbol,
					displayName,
					market,
					price,
					changePct,
					tradingValue == null ? BigDecimal.ZERO : tradingValue));
			if (result.size() >= limit) {
				break;
			}
		}
		return result;
	}

	static boolean isNoisyDomesticRankedName(String name) {
		String upper = name.toUpperCase(Locale.ROOT).trim();
		for (String token : NOISY_KR_NAME_TOKENS) {
			if (upper.contains(token)) {
				return true;
			}
		}
		// Exclude preferred shares ending in "우" / "우B" / "우(전환)" to focus on primary common leaders
		return upper.endsWith("우B") || upper.endsWith("우(전환)");
	}

	static boolean isNoisyOverseasRankedStock(String symbol, String combinedName) {
		if (NOISY_US_SYMBOLS.contains(symbol)) {
			return true;
		}
		String upper = combinedName.toUpperCase(Locale.ROOT);
		for (String token : NOISY_US_NAME_TOKENS) {
			if (upper.contains(token)) {
				return true;
			}
		}
		return false;
	}

	private static String strField(Map<String, Object> row, String key) {
		Object v = row.get(key);
		return v == null ? "" : v.toString().trim();
	}

	private static BigDecimal decField(Map<String, Object> row, String key) {
		String s = strField(row, key).replace(",", "").replace("+", "");
		if (s.isEmpty()) {
			return null;
		}
		try {
			return new BigDecimal(s);
		} catch (NumberFormatException ignored) {
			return null;
		}
	}

	private record RankingEnvelope(String rtCd, String msgCd, String msg1, List<Map<String, Object>> rows) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record DomesticRankResponse(
			@JsonProperty("rt_cd") String rtCd,
			@JsonProperty("msg_cd") String msgCd,
			@JsonProperty("msg1") String msg1,
			List<Map<String, Object>> output
	) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record TokenResponse(@JsonProperty("access_token") String accessToken, @JsonProperty("expires_in") Long expiresIn) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record Output1Response(
			@JsonProperty("rt_cd") String rtCd,
			@JsonProperty("msg_cd") String msgCd,
			@JsonProperty("msg1") String msg1,
			List<Map<String, Object>> output1
	) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record DailyChartResponse(
			@JsonProperty("rt_cd") String rtCd,
			@JsonProperty("msg_cd") String msgCd,
			@JsonProperty("msg1") String msg1,
			List<Map<String, Object>> output2
	) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record QuoteResponse(
			@JsonProperty("rt_cd") String rtCd,
			@JsonProperty("msg_cd") String msgCd,
			@JsonProperty("msg1") String msg1,
			@JsonAlias("output1") Map<String, Object> output
	) {
		QuoteResponse(String rtCd, String msg1, Map<String, Object> output) {
			this(rtCd, null, msg1, output);
		}
	}

	private static final class InMemoryKisTokenStore implements KisTokenStore {
		private CachedToken stored;

		@Override
		public Optional<CachedToken> find(String provider) {
			return Optional.ofNullable(stored);
		}

		@Override
		public void save(String provider, CachedToken token) {
			this.stored = token;
		}

		@Override
		public void delete(String provider) {
			this.stored = null;
		}
	}
}
