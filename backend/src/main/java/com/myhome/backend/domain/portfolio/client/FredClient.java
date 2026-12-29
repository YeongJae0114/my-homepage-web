package com.myhome.backend.domain.portfolio.client;

import com.myhome.backend.domain.portfolio.config.PortfolioProperties;
import com.myhome.backend.domain.portfolio.dto.EconomyDtos.EconomyResponse;
import com.myhome.backend.domain.portfolio.dto.EconomyDtos.Indicator;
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
 * US rates, prices and jobs from FRED. FRED's terms forbid storing its data and using it with AI, so it is fetched when
 * the owner opens the screen, and must not be saved, cached or put into a report or prompt.
 */
@Slf4j
@Component
public class FredClient {

	private record Series(String id, String units, String name, String unit) {
	}

	private record Calendar(int id, String name) {
	}

	/** units: lin as published, pc1 change from a year ago in percent, chg change from the month before. */
	private static final List<Series> SERIES = List.of(
			new Series("DFEDTARU", "lin", "기준금리 (상단)", "%"),
			new Series("DGS2", "lin", "국채 2년물 금리", "%"),
			new Series("DGS10", "lin", "국채 10년물 금리", "%"),
			new Series("CPIAUCSL", "pc1", "소비자물가 (1년 전 대비)", "%"),
			new Series("CPILFESL", "pc1", "근원 소비자물가 (식품·에너지 제외)", "%"),
			new Series("PCEPILFE", "pc1", "근원 PCE 물가 (연준이 보는 물가)", "%"),
			new Series("UNRATE", "lin", "실업률", "%"),
			new Series("PAYEMS", "chg", "새 일자리 (한 달 증가)", "천 명"),
			new Series("VIXCLS", "lin", "VIX 공포지수", ""));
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
			return new EconomyResponse(false, List.of(), List.of());
		}
		LocalDate today = LocalDate.now(ZoneId.of("America/New_York"));
		return new EconomyResponse(true,
				SERIES.parallelStream().map(this::indicator).toList(),
				RELEASES.parallelStream().map(release -> nextRelease(release, today)).filter(Objects::nonNull)
						.sorted(Comparator.comparing(Release::date)).toList());
	}

	/** One figure that cannot be read is shown as missing; the others still appear. */
	private Indicator indicator(Series series) {
		List<JsonNode> rows = new ArrayList<>();
		try {
			// Holidays come as ".", so ask for a few more than the two that are shown.
			for (JsonNode row : get("/series/observations?series_id={id}&units={units}&sort_order=desc&limit=10&file_type=json&api_key={key}",
					series.id(), series.units(), key).path("observations")) {
				if (!".".equals(row.path("value").asString("."))) {
					rows.add(row);
				}
			}
		} catch (RuntimeException exception) {
			// The message would contain the address, and with it the key.
			log.warn("FRED {} unavailable: {}", series.id(), exception.getClass().getSimpleName());
		}
		return new Indicator(series.id(), series.name(), series.unit(), value(rows, 0), value(rows, 1),
				rows.isEmpty() ? null : LocalDate.parse(rows.get(0).path("date").asString()));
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
