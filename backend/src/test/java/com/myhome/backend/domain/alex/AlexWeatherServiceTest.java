package com.myhome.backend.domain.alex;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.myhome.backend.config.AlexProperties;
import com.myhome.backend.domain.alex.AlexBriefingService.Row;
import com.myhome.backend.domain.alex.AlexWeatherService.Weather;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class AlexWeatherServiceTest {

	private final RestClient.Builder forecastBuilder = RestClient.builder().baseUrl("https://forecast.test");
	private final RestClient.Builder airBuilder = RestClient.builder().baseUrl("https://air.test");
	private final MockRestServiceServer forecast = MockRestServiceServer.bindTo(forecastBuilder).build();
	private final MockRestServiceServer air = MockRestServiceServer.bindTo(airBuilder).build();

	@Test
	void tellsTheDayWithRainDustAndWhatToTakeAlong() {
		// Hours count from yesterday's midnight: rain today from 15 to 18, snow tomorrow at 0.
		forecast.expect(requestTo(containsString("latitude=37.26&longitude=127.03")))
				.andRespond(withSuccess(forecastJson(Map.of(24 + 2, 90, 24 + 15, 60, 24 + 17, 70, 48, 50), 48), MediaType.APPLICATION_JSON));
		air.expect(requestTo(containsString("/v1/air-quality")))
				.andRespond(withSuccess("{\"hourly\":{\"pm10\":[%s],\"pm2_5\":[%s]}}".formatted(hours(24, Map.of(), 40), hours(24, Map.of(), 60)),
						MediaType.APPLICATION_JSON));
		AlexWeatherService service = service("수원, 37.26, 127.03");

		Weather weather = service.weather().orElseThrow();
		assertThat(weather.speech()).isEqualTo("오늘 날씨입니다. 지금 기온은 영하 2도이고, 최저 영하 3도, 최고 6도입니다. 낮 기온은 어제보다 4도 높습니다."
				+ " 오후 3시부터 저녁 6시 사이에 비가 올 수 있습니다. 미세먼지는 나쁨 수준입니다. 우산을 챙기세요. 많이 추우니 따뜻하게 입으세요.");
		assertThat(weather.focus().basis()).isEqualTo("수원 · 06:30 기준");
		assertThat(weather.focus().rows()).containsExactly(new Row("지금", "-2° · 체감 -7°"), new Row("최저 / 최고", "-3° / 6°"),
				new Row("어제보다", "+4°"), new Row("비", "15–18시 · 70%"), new Row("미세먼지", "나쁨"));
		assertThat(weather.facts().get("tomorrow")).isEqualTo("최저 1도, 최고 8도. 새벽 12시쯤 눈이 올 수 있습니다.");
		assertThat(weather.facts().toString()).doesNotContain("수원");

		// Asked again within half an hour, nothing is fetched.
		assertThat(service.weather()).containsSame(weather);
		forecast.verify();
	}

	@Test
	void goesOnWithoutTheDust() {
		forecast.expect(requestTo(containsString("/v1/forecast"))).andRespond(withSuccess(forecastJson(Map.of(), 0), MediaType.APPLICATION_JSON));
		air.expect(requestTo(containsString("/v1/air-quality"))).andRespond(withServerError());
		assertThat(service("수원,37.26,127.03").weather().orElseThrow().speech()).contains("비나 눈 소식은 없습니다.").doesNotContain("미세먼지");
	}

	@Test
	void isSilentWithoutAPlaceOrAForecast() {
		assertThat(service("").weather()).isEmpty();
		assertThat(service("수원").weather()).isEmpty();
		forecast.expect(requestTo(containsString("/v1/forecast"))).andRespond(withServerError());
		assertThat(service("수원,37.26,127.03").weather()).isEmpty();
	}

	private AlexWeatherService service(String place) {
		return new AlexWeatherService(new AlexProperties("", "", place), forecastBuilder.build(), airBuilder.build(),
				Clock.fixed(Instant.parse("2026-12-22T21:30:00Z"), ZoneOffset.UTC));
	}

	private static String forecastJson(Map<Integer, Integer> rain, int snowyHour) {
		return """
				{"current":{"temperature_2m":-2.3,"apparent_temperature":-6.6},
				 "hourly":{"precipitation_probability":[%s],"snowfall":[%s]},
				 "daily":{"temperature_2m_max":[2.4,6.4,7.9,5.8],"temperature_2m_min":[-5.4,-2.9,1.1,-1.6]}}
				""".formatted(hours(96, rain, 0), hours(96, snowyHour == 0 ? Map.of() : Map.of(snowyHour, 1), 0));
	}

	private static String hours(int count, Map<Integer, Integer> special, int usual) {
		return IntStream.range(0, count).mapToObj(hour -> String.valueOf(special.getOrDefault(hour, usual))).collect(Collectors.joining(","));
	}
}
