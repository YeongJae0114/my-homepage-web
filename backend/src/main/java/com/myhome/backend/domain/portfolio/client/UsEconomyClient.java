package com.myhome.backend.domain.portfolio.client;

import com.myhome.backend.domain.portfolio.config.PortfolioProperties;
import com.myhome.backend.domain.portfolio.dto.EconomyDtos.Indicator;
import com.myhome.backend.domain.portfolio.dto.EconomyDtos.Point;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

/**
 * US rates, prices and jobs straight from the agencies that publish them (New York Fed, Treasury, Bureau of Labor
 * Statistics). No keys. Unlike FRED's copy of the same figures, these may be kept and explained by AI.
 */
@Slf4j
@Component
public class UsEconomyClient {

	public static final String TARGET_NAME = "기준금리 (상단)";
	public static final String TEN_YEARS_NAME = "국채 10년물 금리";
	public static final String PRICES_NAME = "소비자물가 (1년 전 대비)";

	private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
	/** The labor bureau answers 25 calls a day without a key. */
	private static final Duration KEEP = Duration.ofHours(3);
	private static final Duration RETRY = Duration.ofMinutes(20);
	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

	private static final Indicator TARGET = blank(TARGET_NAME, "%", "미국 중앙은행이 정하는 금리입니다. 오르면 빌리는 돈이 비싸져 주식에는 보통 부담입니다.", false);
	private static final Indicator TWO_YEARS = blank("국채 2년물 금리", "%", "앞으로 1~2년의 기준금리를 시장이 어떻게 보는지 담겨 있습니다.", false);
	private static final Indicator TEN_YEARS = blank(TEN_YEARS_NAME, "%", "안전한 투자의 수익률입니다. 높을수록 주식, 특히 성장주의 매력이 줄어듭니다.", false);
	private static final Indicator PRICES = blank(PRICES_NAME, "%", "생활 물가가 1년 동안 오른 정도입니다. 연준의 목표는 2% 근처입니다.", true);
	private static final Indicator CORE_PRICES = blank("근원 소비자물가 (식품·에너지 제외)", "%", "출렁임이 큰 식품과 에너지를 뺀 물가입니다. 물가의 진짜 흐름을 봅니다.", true);
	private static final Indicator UNEMPLOYMENT = blank("실업률", "%", "일자리를 찾는데 못 구한 사람의 비율입니다. 빠르게 오르면 경기가 나빠진다는 신호입니다.", true);
	private static final Indicator PAYROLLS = blank("새 일자리 (한 달 증가)", "천 명", "농업을 뺀 일자리가 한 달 동안 늘어난 수입니다. 경기가 얼마나 활발한지 봅니다.", true);

	private record Held(List<Indicator> items, Instant until) {
	}

	private final RestClient restClient;
	private final Clock clock;
	private final Map<String, Held> held = new HashMap<>();

	@Autowired
	public UsEconomyClient(PortfolioProperties properties) {
		this(RestClient.builder().requestFactory(timeouts(properties.effectiveRequestTimeout().multipliedBy(2))).build(), Clock.systemUTC());
	}

	UsEconomyClient(RestClient restClient, Clock clock) {
		this.restClient = restClient;
		this.clock = clock;
	}

	/** One agency that does not answer costs only its own figures. */
	public synchronized List<Indicator> fetch() {
		LocalDate today = LocalDate.ofInstant(clock.instant(), NEW_YORK);
		List<Indicator> all = new ArrayList<>();
		all.addAll(held("New York Fed", List.of(TARGET), () -> List.of(target(today))));
		all.addAll(held("Treasury", List.of(TWO_YEARS, TEN_YEARS), () -> yields(today)));
		all.addAll(held("BLS", List.of(PRICES, CORE_PRICES, UNEMPLOYMENT, PAYROLLS), () -> prices(today)));
		return all;
	}

	/** After a failure the last good figures stay; each carries its own date. */
	private List<Indicator> held(String source, List<Indicator> blank, Supplier<List<Indicator>> fetch) {
		Held known = held.get(source);
		if (known != null && clock.instant().isBefore(known.until())) {
			return known.items();
		}
		Held next;
		try {
			next = new Held(fetch.get(), clock.instant().plus(KEEP));
		} catch (RuntimeException exception) {
			log.warn("{} figures unavailable: {}", source, exception.toString());
			next = new Held(known == null ? blank : known.items(), clock.instant().plus(RETRY));
		}
		held.put(source, next);
		return next.items();
	}

	private Indicator target(LocalDate today) {
		JsonNode rows = get("https://markets.newyorkfed.org/api/rates/unsecured/effr/search.json?startDate={from}&endDate={to}&type=rate",
				JsonNode.class, today.minusDays(372), today).path("refRates");
		TreeMap<LocalDate, BigDecimal> targets = new TreeMap<>();
		rows.forEach(row -> targets.put(LocalDate.parse(row.path("effectiveDate").asString()), row.path("targetRateTo").decimalValue()));
		BigDecimal now = targets.lastEntry().getValue();
		// The rate stays put for weeks, so the one before it is the last different one.
		BigDecimal before = targets.descendingMap().values().stream().filter(rate -> rate.compareTo(now) != 0).findFirst().orElse(null);
		return filled(TARGET, now, before, yearAgo(targets), targets.lastKey(), lastYear(targets));
	}

	private List<Indicator> yields(LocalDate today) {
		TreeMap<LocalDate, BigDecimal> two = new TreeMap<>();
		TreeMap<LocalDate, BigDecimal> ten = new TreeMap<>();
		for (int year : new int[] {today.getYear() - 1, today.getYear()}) {
			String csv = get("https://home.treasury.gov/resource-center/data-chart-center/interest-rates/daily-treasury-rates.csv/{year}/all"
					+ "?type=daily_treasury_yield_curve&field_tdr_date_value={year}&_format=csv", String.class, year, year);
			List<String[]> rows = csv.lines().filter(line -> !line.isBlank()).map(line -> line.replace("\"", "").split(",", -1)).toList();
			if (rows.isEmpty()) {
				// The first days of January.
				continue;
			}
			List<String> header = Arrays.asList(rows.get(0));
			for (String[] row : rows.subList(1, rows.size())) {
				LocalDate date = LocalDate.parse(row[0], DateTimeFormatter.ofPattern("MM/dd/yyyy"));
				two.put(date, new BigDecimal(row[header.indexOf("2 Yr")]));
				ten.put(date, new BigDecimal(row[header.indexOf("10 Yr")]));
			}
		}
		return List.of(latest(TWO_YEARS, two), latest(TEN_YEARS, ten));
	}

	private static Indicator latest(Indicator blank, TreeMap<LocalDate, BigDecimal> values) {
		var before = values.lowerEntry(values.lastKey());
		return filled(blank, values.lastEntry().getValue(), before == null ? null : before.getValue(), yearAgo(values), values.lastKey(), lastYear(values));
	}

	private static List<Point> lastYear(TreeMap<LocalDate, BigDecimal> values) {
		return values.tailMap(values.lastKey().minusYears(1)).entrySet().stream().map(entry -> new Point(entry.getKey(), entry.getValue())).toList();
	}

	private static BigDecimal yearAgo(TreeMap<LocalDate, BigDecimal> values) {
		var entry = values.floorEntry(values.lastKey().minusYears(1));
		return entry == null ? null : entry.getValue();
	}

	private List<Indicator> prices(LocalDate today) {
		JsonNode body = restClient.post().uri("https://api.bls.gov/publicAPI/v1/timeseries/data/").contentType(MediaType.APPLICATION_JSON)
				.body(Map.of("seriesid", List.of("CUUR0000SA0", "CUUR0000SA0L1E", "LNS14000000", "CES0000000001"),
						"startyear", String.valueOf(today.getYear() - 3), "endyear", String.valueOf(today.getYear())))
				.retrieve().body(JsonNode.class);
		Map<String, TreeMap<YearMonth, BigDecimal>> series = new HashMap<>();
		for (JsonNode one : body.path("Results").path("series")) {
			TreeMap<YearMonth, BigDecimal> months = new TreeMap<>();
			for (JsonNode row : one.path("data")) {
				String period = row.path("period").asString();
				// "-" marks a month that was never published; M13 is a yearly average.
				if (period.matches("M(0[1-9]|1[0-2])") && row.path("value").asString().matches("-?[\\d.]+")) {
					months.put(YearMonth.of(row.path("year").asInt(), Integer.parseInt(period.substring(1))), new BigDecimal(row.path("value").asString()));
				}
			}
			series.put(one.path("seriesID").asString(), months);
		}
		return List.of(monthly(PRICES, changes(series.get("CUUR0000SA0"), 12)), monthly(CORE_PRICES, changes(series.get("CUUR0000SA0L1E"), 12)),
				monthly(UNEMPLOYMENT, series.get("LNS14000000")), monthly(PAYROLLS, changes(series.get("CES0000000001"), 1)));
	}

	/** Percent change over a year, or the plain difference from the month before. */
	private static TreeMap<YearMonth, BigDecimal> changes(TreeMap<YearMonth, BigDecimal> levels, int months) {
		TreeMap<YearMonth, BigDecimal> changes = new TreeMap<>();
		levels.forEach((month, level) -> {
			BigDecimal base = levels.get(month.minusMonths(months));
			if (base != null) {
				BigDecimal difference = level.subtract(base);
				changes.put(month, months == 1 ? difference : difference.multiply(HUNDRED).divide(base, 1, RoundingMode.HALF_UP));
			}
		});
		return changes;
	}

	private static Indicator monthly(Indicator blank, TreeMap<YearMonth, BigDecimal> values) {
		YearMonth last = values.lastKey();
		TreeMap<LocalDate, BigDecimal> days = new TreeMap<>();
		values.forEach((month, value) -> days.put(month.atDay(1), value));
		return filled(blank, values.get(last), values.get(last.minusMonths(1)), values.get(last.minusYears(1)), last.atDay(1), lastYear(days));
	}

	private static Indicator blank(String name, String unit, String meaning, boolean monthly) {
		return new Indicator(name, unit, meaning, monthly, null, null, null, null, List.of());
	}

	private static Indicator filled(Indicator blank, BigDecimal value, BigDecimal previous, BigDecimal yearAgo, LocalDate date,
			List<Point> history) {
		return new Indicator(blank.name(), blank.unit(), blank.meaning(), blank.monthly(), value, previous, yearAgo, date, history);
	}

	private <T> T get(String url, Class<T> type, Object... values) {
		T body = restClient.get().uri(url, values).retrieve().body(type);
		if (body == null) {
			throw new IllegalStateException("empty answer");
		}
		return body;
	}

	private static SimpleClientHttpRequestFactory timeouts(Duration timeout) {
		SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(timeout);
		factory.setReadTimeout(timeout);
		return factory;
	}
}
