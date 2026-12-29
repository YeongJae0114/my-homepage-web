package com.myhome.backend.domain.portfolio.client;

import com.myhome.backend.domain.portfolio.config.PortfolioProperties;
import com.myhome.backend.domain.portfolio.dto.EconomyDtos.EconomyResponse;
import com.myhome.backend.domain.portfolio.dto.EconomyDtos.Indicator;
import com.myhome.backend.domain.portfolio.dto.EconomyDtos.Point;
import com.myhome.backend.domain.portfolio.dto.EconomyDtos.Release;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

/**
 * What the agencies behind UsEconomyClient do not offer without a key: PCE prices, the VIX and release dates. FRED's terms
 * forbid storing its data and using it with AI, so it is fetched when the owner opens the screen, and must not be saved,
 * cached or put into a report or prompt.
 */
@Slf4j
@Component
public class FredClient {

	private record Series(String id, String units, String name, String unit, String meaning, boolean monthly) {
	}

	private record Calendar(int id, String name) {
	}

	/** units: lin as published, pc1 change from a year ago in percent. */
	private static final List<Series> SERIES = List.of(
			new Series("PCEPILFE", "pc1", "근원 PCE 물가 (1년 전 대비)", "%", "연준이 금리를 정할 때 가장 중요하게 보는 물가입니다. 목표는 2%입니다.", true),
			new Series("VIXCLS", "lin", "VIX 공포지수", "", "시장이 예상하는 출렁임입니다. 보통 20 아래면 차분하고 30을 넘으면 불안이 큰 상태로 봅니다.", false));
	private static final List<Calendar> RELEASES = List.of(
			new Calendar(10, "소비자물가 (CPI)"), new Calendar(50, "고용 (실업률·일자리)"),
			new Calendar(54, "PCE 물가"), new Calendar(53, "경제성장률 (GDP)"));

	private final RestClient restClient;
	private final String baseUrl;
	private final String key;

	@Autowired
	public FredClient(PortfolioProperties properties, @Value("${portfolio.fred-key:}") String key) {
		this(RestClient.builder().requestFactory(timeouts(properties.effectiveRequestTimeout())).build(),
				"https://api.stlouisfed.org/fred", key);
	}

	FredClient(RestClient restClient, String baseUrl, String key) {
		this.restClient = restClient;
		this.baseUrl = baseUrl;
		this.key = key.trim();
	}

	public EconomyResponse fetch() {
		if (key.isEmpty()) {
			return new EconomyResponse(List.of(), List.of(), null);
		}
		LocalDate today = LocalDate.now(ZoneId.of("America/New_York"));
		return new EconomyResponse(
				SERIES.parallelStream().map(this::indicator).toList(),
				RELEASES.parallelStream().map(release -> nextRelease(release, today)).filter(Objects::nonNull)
						.sorted(Comparator.comparing(Release::date)).toList(), null);
	}

	/** One figure that cannot be read is shown as missing; the others still appear. */
	private Indicator indicator(Series series) {
		List<JsonNode> rows = new ArrayList<>();
		try {
			// A year for the chart. Holidays come as ".", so a few more than the trading days of a year.
			for (JsonNode row : get("/series/observations?series_id={id}&units={units}&sort_order=desc&limit={limit}&file_type=json&api_key={key}",
					series.id(), series.units(), series.monthly() ? 13 : 262, key).path("observations")) {
				if (!".".equals(row.path("value").asString("."))) {
					rows.add(row);
				}
			}
		} catch (RuntimeException exception) {
			// The message would contain the address, and with it the key.
			log.warn("FRED {} unavailable: {}", series.id(), exception.getClass().getSimpleName());
		}
		return new Indicator(series.name(), series.unit(), series.meaning(), series.monthly(), value(rows, 0), value(rows, 1), null,
				rows.isEmpty() ? null : date(rows.get(0)),
				rows.stream().map(row -> new Point(date(row), new BigDecimal(row.path("value").asString())))
						.sorted(Comparator.comparing(Point::date)).toList());
	}

	private Release nextRelease(Calendar release, LocalDate today) {
		try {
			JsonNode dates = get("/release/dates?release_id={id}&realtime_start={today}&include_release_dates_with_no_data=true"
					+ "&sort_order=asc&limit=1&file_type=json&api_key={key}", release.id(), today, key).path("release_dates");
			return dates.isEmpty() ? null : new Release(release.name(), LocalDate.parse(dates.path(0).path("date").asString()));
		} catch (RuntimeException exception) {
			log.warn("FRED release {} unavailable: {}", release.id(), exception.getClass().getSimpleName());
			return null;
		}
	}

	private static LocalDate date(JsonNode row) {
		return LocalDate.parse(row.path("date").asString());
	}

	private static BigDecimal value(List<JsonNode> rows, int index) {
		return rows.size() <= index ? null : new BigDecimal(rows.get(index).path("value").asString());
	}

	private JsonNode get(String path, Object... values) {
		JsonNode body = restClient.get().uri(baseUrl + path, values).retrieve().body(JsonNode.class);
		return Objects.requireNonNull(body);
	}

	private static SimpleClientHttpRequestFactory timeouts(Duration timeout) {
		SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(timeout);
		factory.setReadTimeout(timeout);
		return factory;
	}
}
