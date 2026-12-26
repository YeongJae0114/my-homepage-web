package com.myhome.backend.domain.alex;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.myhome.backend.config.AlexProperties;
import com.myhome.backend.domain.alex.AlexBriefingService.Focus;
import com.myhome.backend.domain.alex.AlexBriefingService.Row;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.IntStream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

/** The weather at the place in the settings, from Open-Meteo. */
@Slf4j
@Service
public class AlexWeatherService {

	/** @param facts for the AI; without the place, which only the phone needs to see */
	public record Weather(ZonedDateTime readAt, String caption, String speech, Focus focus, Map<String, String> facts) {
	}

	/** Compact one-line weather for the bedside clock screen. */
	public record WeatherBrief(String place, int currentTemp, int lowTemp, int highTemp, String summary) {
	}

	private record Place(String name, BigDecimal latitude, BigDecimal longitude) {
	}

	private record Forecast(Current current, Hourly hourly, Daily daily) {
	}

	private record Current(@JsonProperty("temperature_2m") BigDecimal temperature, @JsonProperty("apparent_temperature") BigDecimal feels) {
	}

	private record Hourly(@JsonProperty("precipitation_probability") List<Integer> probability, List<BigDecimal> snowfall) {
	}

	private record Daily(@JsonProperty("temperature_2m_max") List<BigDecimal> high, @JsonProperty("temperature_2m_min") List<BigDecimal> low) {
	}

	private record Air(AirHourly hourly) {
	}

	private record AirHourly(List<BigDecimal> pm10, @JsonProperty("pm2_5") List<BigDecimal> pm25) {
	}

	/** The hours of a day in which it may rain or snow; [to] is the end of the last one. */
	private record Rain(String kind, int from, int to, int probability) {
	}

	private static final Duration FRESH_FOR = Duration.ofMinutes(30);
	private static final Duration TIMEOUT = Duration.ofSeconds(4);
	private static final int LIKELY = 40;
	/** The answer starts with yesterday. */
	private static final int TODAY = 1;
	private static final List<String> GRADES = List.of("좋음", "보통", "나쁨", "매우 나쁨");

	private final AlexProperties properties;
	private final RestClient forecastClient;
	private final RestClient airClient;
	private final Clock clock;
	private Weather last;
	private WeatherBrief lastBrief;

	@Autowired
	public AlexWeatherService(AlexProperties properties) {
		this(properties, client("https://api.open-meteo.com"), client("https://air-quality-api.open-meteo.com"), Clock.systemUTC());
	}

	AlexWeatherService(AlexProperties properties, RestClient forecastClient, RestClient airClient, Clock clock) {
		this.properties = properties;
		this.forecastClient = forecastClient;
		this.airClient = airClient;
		this.clock = clock;
	}

	private static RestClient client(String address) {
		SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(TIMEOUT);
		factory.setReadTimeout(TIMEOUT);
		return RestClient.builder().requestFactory(factory).baseUrl(address).build();
	}

	/** Empty without a place or when the forecast cannot be read. */
	public synchronized Optional<Weather> weather() {
		return weather(false);
	}

	/** Compact weather summary for the bedside clock screen, reusing the 30-minute cache. */
	public synchronized Optional<WeatherBrief> brief() {
		return weather(false).map(ignored -> lastBrief);
	}

	public synchronized Optional<Weather> weather(boolean forceRefresh) {
		ZonedDateTime now = clock.instant().atZone(ZoneId.of("Asia/Seoul"));
		if (!forceRefresh && last != null && last.readAt().toLocalDate().equals(now.toLocalDate())
				&& Duration.between(last.readAt(), now).compareTo(FRESH_FOR) < 0) {
			return Optional.of(last);
		}
		Place place = place(properties.weatherPlace());
		if (place == null) {
			return Optional.empty();
		}
		try {
			Forecast forecast = forecastClient.get().uri(uri -> uri.path("/v1/forecast")
							.queryParam("latitude", place.latitude()).queryParam("longitude", place.longitude())
							.queryParam("current", "temperature_2m,apparent_temperature")
							.queryParam("hourly", "precipitation_probability,snowfall")
							.queryParam("daily", "temperature_2m_max,temperature_2m_min")
							.queryParam("timezone", "Asia/Seoul").queryParam("past_days", 1).queryParam("forecast_days", 3).build())
					.retrieve().body(Forecast.class);
			Integer dust = dust(place, now);
			last = describe(place, now, forecast, dust);
			lastBrief = summarize(place, now, forecast, dust);
			return Optional.of(last);
		} catch (RuntimeException exception) {
			// Without the message, which holds the address with the coordinates.
			log.warn("Alex could not read the weather: {}", exception.getClass().getSimpleName());
			return Optional.empty();
		}
	}

	private static WeatherBrief summarize(Place place, ZonedDateTime now, Forecast forecast, Integer dust) {
		int current = whole(forecast.current().temperature());
		int low = whole(forecast.daily().low().get(TODAY));
		int high = whole(forecast.daily().high().get(TODAY));
		Rain rain = rain(forecast.hourly(), TODAY, now.getHour());
		String detail;
		if (rain != null) {
			detail = "%s %d%%".formatted(rain.kind(), rain.probability());
		} else if (dust != null && dust >= 2) {
			detail = "미세먼지 " + GRADES.get(dust);
		} else {
			detail = "%d° / %d°".formatted(low, high);
		}
		return new WeatherBrief(place.name(), current, low, high, "%s %d° · %s".formatted(place.name(), current, detail));
	}

	/** "수원,37.26,127.03" */
	private static Place place(String setting) {
		if (!StringUtils.hasText(setting)) {
			return null;
		}
		String[] parts = setting.trim().split("\\s*,\\s*");
		try {
			return new Place(parts[0], new BigDecimal(parts[1]), new BigDecimal(parts[2]));
		} catch (RuntimeException exception) {
			log.warn("alex.weather-place must look like: name,latitude,longitude");
			return null;
		}
	}

	/** The worse of the two Korean grades for the rest of the day, 0 to 3; null when it cannot be read. */
	private Integer dust(Place place, ZonedDateTime now) {
		try {
			AirHourly air = airClient.get().uri(uri -> uri.path("/v1/air-quality")
							.queryParam("latitude", place.latitude()).queryParam("longitude", place.longitude())
							.queryParam("hourly", "pm10,pm2_5").queryParam("timezone", "Asia/Seoul").queryParam("forecast_days", 1).build())
					.retrieve().body(Air.class).hourly();
			return Math.max(grade(air.pm10(), now.getHour(), 30, 80, 150), grade(air.pm25(), now.getHour(), 15, 35, 75));
		} catch (RuntimeException exception) {
			log.warn("Alex could not read the fine dust: {}", exception.getClass().getSimpleName());
			return null;
		}
	}

	private static int grade(List<BigDecimal> hours, int from, int good, int normal, int bad) {
		long mean = Math.round(hours.subList(from, hours.size()).stream().filter(Objects::nonNull).mapToDouble(BigDecimal::doubleValue)
				.average().orElseThrow());
		return mean <= good ? 0 : mean <= normal ? 1 : mean <= bad ? 2 : 3;
	}

	private static Weather describe(Place place, ZonedDateTime now, Forecast forecast, Integer dust) {
		int current = whole(forecast.current().temperature());
		int feels = whole(forecast.current().feels());
		int low = whole(forecast.daily().low().get(TODAY));
		int high = whole(forecast.daily().high().get(TODAY));
		int warmer = high - whole(forecast.daily().high().get(TODAY - 1));
		boolean rainKnown = forecast.hourly().probability().stream().skip(TODAY * 24L).limit(24).anyMatch(Objects::nonNull);
		Rain rain = rain(forecast.hourly(), TODAY, now.getHour());

		List<String> speech = new ArrayList<>();
		speech.add("오늘 날씨입니다. 지금 기온은 %s이고, 최저 %s, 최고 %s입니다.".formatted(degrees(current), degrees(low), degrees(high)));
		speech.add(Math.abs(warmer) < 2 ? "낮 기온은 어제와 비슷합니다."
				: "낮 기온은 어제보다 %d도 %s.".formatted(Math.abs(warmer), warmer > 0 ? "높습니다" : "낮습니다"));
		if (rainKnown) {
			speech.add(rain == null ? "비나 눈 소식은 없습니다." : spoken(rain) + ".");
		}
		if (dust != null) {
			speech.add("미세먼지는 " + GRADES.get(dust) + " 수준입니다.");
		}
		speech.addAll(advice(rain, Math.min(feels, low), low, high, dust));

		List<Row> rows = new ArrayList<>(List.of(
				new Row("지금", "%d° · 체감 %d°".formatted(current, feels)),
				new Row("최저 / 최고", "%d° / %d°".formatted(low, high)),
				new Row("어제보다", "%+d°".formatted(warmer))));
		if (rainKnown) {
			rows.add(rain == null ? new Row("비·눈", "없음") : new Row(rain.kind(), "%d–%d시 · %d%%".formatted(rain.from(), rain.to(), rain.probability())));
		}
		if (dust != null) {
			rows.add(new Row("미세먼지", GRADES.get(dust)));
		}
		String caption = rain == null ? "지금 %s\n최고 %s".formatted(degrees(current), degrees(high)) : "오늘 %s 소식이\n있습니다".formatted(rain.kind());
		String text = String.join(" ", speech);
		return new Weather(now, caption, text,
				new Focus("weather", "%s · %tR 기준".formatted(place.name(), now), null, null, null, null, "Open-Meteo · CAMS", null, rows),
				Map.of("today", text, "tomorrow", outlook(forecast, TODAY + 1), "dayAfterTomorrow", outlook(forecast, TODAY + 2)));
	}

	private static String outlook(Forecast forecast, int day) {
		Rain rain = rain(forecast.hourly(), day, 0);
		return "최저 %s, 최고 %s. %s.".formatted(degrees(whole(forecast.daily().low().get(day))), degrees(whole(forecast.daily().high().get(day))),
				rain == null ? "비나 눈 소식은 없습니다" : spoken(rain));
	}

	/** ponytail: one span from the first to the last likely hour, even if it is dry in between. */
	private static Rain rain(Hourly hourly, int day, int fromHour) {
		List<Integer> hours = IntStream.range(fromHour, 24).boxed().filter(hour -> probability(hourly, day, hour) >= LIKELY).toList();
		if (hours.isEmpty()) {
			return null;
		}
		long snowy = hours.stream().map(hour -> hourly.snowfall().get(day * 24 + hour)).filter(snow -> snow != null && snow.signum() > 0).count();
		String kind = snowy == 0 ? "비" : snowy == hours.size() ? "눈" : "비나 눈";
		return new Rain(kind, hours.get(0), hours.get(hours.size() - 1) + 1, hours.stream().mapToInt(hour -> probability(hourly, day, hour)).max().getAsInt());
	}

	private static int probability(Hourly hourly, int day, int hour) {
		return Objects.requireNonNullElse(hourly.probability().get(day * 24 + hour), 0);
	}

	private static String spoken(Rain rain) {
		String when = rain.to() - rain.from() == 1 ? hour(rain.from()) + "쯤" : hour(rain.from()) + "부터 " + hour(rain.to()) + " 사이에";
		return "%s %s 올 수 있습니다".formatted(when, rain.kind().endsWith("비") ? "비가" : rain.kind() + "이");
	}

	private static String hour(int hour) {
		String part = hour < 6 ? "새벽" : hour < 12 ? "오전" : hour == 12 ? "낮" : hour < 18 ? "오후" : hour < 21 ? "저녁" : "밤";
		return "%s %d시".formatted(part, hour == 0 ? 12 : hour > 12 ? hour - 12 : hour);
	}

	/** At most two, the most useful first. */
	private static List<String> advice(Rain rain, int coldest, int low, int high, Integer dust) {
		List<String> advice = new ArrayList<>();
		if (rain != null) {
			advice.add("우산을 챙기세요.");
		}
		if (coldest <= -5) {
			advice.add("많이 추우니 따뜻하게 입으세요.");
		} else if (high >= 33) {
			advice.add("많이 더우니 물을 자주 드세요.");
		}
		if (dust != null && dust >= 2) {
			advice.add("마스크를 챙기시는 게 좋겠습니다.");
		}
		if (high - low >= 10) {
			advice.add("일교차가 크니 겉옷을 챙기세요.");
		}
		return advice.subList(0, Math.min(2, advice.size()));
	}

	private static String degrees(int temperature) {
		return (temperature < 0 ? "영하 " : "") + Math.abs(temperature) + "도";
	}

	private static int whole(BigDecimal value) {
		return value.setScale(0, RoundingMode.HALF_UP).intValueExact();
	}
}
