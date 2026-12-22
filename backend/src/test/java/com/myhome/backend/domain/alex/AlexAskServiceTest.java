package com.myhome.backend.domain.alex;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.myhome.backend.config.AlexProperties;
import com.myhome.backend.domain.alex.AlexAskService.AskRequest;
import com.myhome.backend.domain.alex.AlexAskService.AskResponse;
import com.myhome.backend.domain.alex.AlexAskService.State;
import com.myhome.backend.domain.alex.AlexAskService.Turn;
import com.myhome.backend.domain.alex.AlexBriefingService.Focus;
import com.myhome.backend.domain.alex.AlexBriefingService.Mover;
import com.myhome.backend.domain.alex.AlexMarketService.MarketResponse;
import com.myhome.backend.domain.alex.AlexMarketService.QuoteResponse;
import com.myhome.backend.domain.alex.AlexMarketService.Session;
import com.myhome.backend.domain.alex.AlexWeatherService.Weather;
import com.myhome.backend.domain.portfolio.client.GeminiReportClient;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.service.AiUsageService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.match.MockRestRequestMatchers;
import org.springframework.test.web.client.response.MockRestResponseCreators;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

class AlexAskServiceTest {

	private static final Instant NOW = Instant.parse("2026-12-22T04:30:00Z");

	private final AlexMarketService market = mock(AlexMarketService.class);
	private final AlexBriefingService briefing = mock(AlexBriefingService.class);
	private final AlexWeatherService weather = mock(AlexWeatherService.class);
	private final GeminiReportClient gemini = mock(GeminiReportClient.class);
	private final AiUsageService usage = mock(AiUsageService.class);
	private final Instrument nvidia = mock(Instrument.class);
	private final Focus chart = new Focus("stock", "12월 21일 마감 기준", List.of(), List.of(), null, null, null, null);
	private AlexCounter counter;
	private AlexAskService service;

	@BeforeEach
	void setUp() {
		DriverManagerDataSource dataSource = new DriverManagerDataSource(
				"jdbc:h2:mem:ask_" + System.nanoTime() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
		new ResourceDatabasePopulator(new ClassPathResource("db/migration/V22__create_alex_briefings.sql")).execute(dataSource);
		counter = new AlexCounter(JdbcClient.create(dataSource));
		service = new AlexAskService(market, briefing, weather, counter, gemini, usage, JsonMapper.builder().build(), Clock.fixed(NOW, ZoneOffset.UTC));

		when(nvidia.getName()).thenReturn("엔비디아");
		when(nvidia.getSymbol()).thenReturn("NVDA");
		Mover mover = new Mover(nvidia, new QuoteResponse("엔비디아", "USD", new BigDecimal("184.20"), new BigDecimal("3.24"), NOW));
		when(briefing.myStocks()).thenReturn(List.of(nvidia));
		when(briefing.biggestMoves(eq(List.of(nvidia)), any())).thenReturn(List.of(mover));
		when(briefing.stockFocus(eq(mover), any())).thenReturn(chart);
		when(market.market()).thenReturn(new MarketResponse(Session.KR_OPEN,
				List.of(new QuoteResponse("KOSPI", null, new BigDecimal("3120.55"), new BigDecimal("0.80"), NOW))));
	}

	@Test
	void answersWithRealPricesAndTheChartOfTheNamedStock() {
		says("엔비디아는 3.2% 올라 184달러입니다.", "stock");
		AskResponse response = service.ask(new AskRequest("엔비디아 어때?", null));
		assertThat(response).isEqualTo(new AskResponse(State.ANSWERED, "엔비디아는 3.2% 올라 184달러입니다.", chart));
	}

	@Test
	void dropsAPriceTheAiMadeUp() {
		says("엔비디아는 7.7% 올랐습니다.", "stock");
		assertThat(service.ask(new AskRequest("엔 비디아 어때?", null)).answer()).isEqualTo("엔비디아 3.2% 상승했습니다.");
		says("코스피는 9,999포인트입니다.", "market");
		AskResponse response = service.ask(new AskRequest("시장 어때?", List.of()));
		assertThat(response.answer()).isEqualTo("정확한 숫자를 확인하지 못했어요.");
		assertThat(response.focus().basis()).isEqualTo("13:30 기준");
	}

	@Test
	void answersAboutTheWeatherOnlyWithForecastNumbers() {
		Focus table = new Focus("weather", "수원 · 13:30 기준", null, null, null, null, "Open-Meteo · CAMS", null, List.of());
		when(weather.weather()).thenReturn(Optional.of(new Weather(null, "", "", table, Map.of("tomorrow", "최저 영하 3도, 최고 5도."))));
		says("내일은 최고 5도입니다.", "weather");
		assertThat(service.ask(new AskRequest("내일 날씨 어때?", null))).isEqualTo(new AskResponse(State.ANSWERED, "내일은 최고 5도입니다.", table));
		says("내일은 최고 9도입니다.", "weather");
		assertThat(service.ask(new AskRequest("내일 날씨 어때?", null)).answer()).isEqualTo("정확한 날씨를 확인하지 못했어요.");
	}

	@Test
	void aFollowUpIsAboutTheStockNamedBefore() {
		says("새 칩 주문이 늘었다는 소식이 있었습니다.", "stock");
		AskResponse response = service.ask(new AskRequest("왜 올랐어?", List.of(new Turn("엔비디아 어때?", "3.2% 올랐습니다."))));
		assertThat(response.focus()).isEqualTo(chart);
		// The owner's own words never go to the free key.
		verify(gemini).writeForAlex(anyString(), contains("왜 올랐어?"), eq(true));
	}

	@Test
	void stopsAtFiftyQuestionsADayAndAtTheBudgetOfTheMonth() {
		says("네.", "none");
		for (int i = 0; i < AlexAskService.QUESTIONS_PER_DAY; i++) {
			assertThat(service.ask(new AskRequest("안녕", null)).state()).isEqualTo(State.ANSWERED);
		}
		assertThat(service.ask(new AskRequest("안녕", null)).state()).isEqualTo(State.DAILY_LIMIT);
		when(usage.isExhausted(AiUsageService.ALEX)).thenReturn(true);
		assertThat(service.ask(new AskRequest("안녕", null)).state()).isEqualTo(State.MONTHLY_LIMIT);
	}

	@Test
	void saysSoWhenTheAiIsAway() {
		when(gemini.writeForAlex(anyString(), anyString(), eq(true))).thenThrow(new IllegalStateException("down"));
		assertThat(service.ask(new AskRequest("안녕", null))).isEqualTo(new AskResponse(State.UNAVAILABLE, null, null));
	}

	@Test
	void speaksWithGoogleOnlyWithAKeyAndWithinTheFreeCharacters() {
		RestClient.Builder builder = RestClient.builder().baseUrl("https://tts.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		RestClient client = builder.build();
		assertThat(new AlexVoiceService(new AlexProperties("", "", ""), counter, client).speak("안녕")).isEmpty();

		server.expect(MockRestRequestMatchers.requestTo("https://tts.test/v1/text:synthesize"))
				.andExpect(MockRestRequestMatchers.method(HttpMethod.POST))
				.andExpect(MockRestRequestMatchers.header("X-Goog-Api-Key", "key"))
				.andExpect(MockRestRequestMatchers.jsonPath("$.input.text").value("안녕"))
				.andRespond(MockRestResponseCreators.withSuccess("{\"audioContent\":\"AQID\"}", MediaType.APPLICATION_JSON));
		AlexVoiceService voice = new AlexVoiceService(new AlexProperties("", "key", ""), counter, client);
		assertThat(voice.speak("안녕")).hasValueSatisfying(audio -> assertThat(audio).containsExactly(1, 2, 3));
		assertThat(voice.speak("가".repeat(AlexVoiceService.MONTHLY_CHARACTERS))).isEmpty();
		server.verify();
		verify(gemini, never()).writeForAlex(anyString(), anyString(), eq(false));
	}

	private void says(String answer, String show) {
		when(gemini.writeForAlex(anyString(), anyString(), eq(true))).thenReturn(
				"{\"answer\":\"%s\",\"show\":\"%s\",\"newsId\":null,\"newsTitle\":null,\"newsBody\":null}".formatted(answer, show));
	}
}
