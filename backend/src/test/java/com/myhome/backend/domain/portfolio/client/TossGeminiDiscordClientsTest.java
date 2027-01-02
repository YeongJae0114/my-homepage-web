package com.myhome.backend.domain.portfolio.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.ExpectedCount.times;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;

import com.myhome.backend.domain.portfolio.config.PortfolioProperties;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.StructuredReportContent;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportType;
import com.myhome.backend.domain.portfolio.entity.NotificationLog;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.DeliveryStatus;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.EventType;
import com.myhome.backend.domain.portfolio.repository.NotificationLogRepository;
import com.myhome.backend.domain.portfolio.service.AiUsageService;
import com.myhome.backend.domain.portfolio.service.CandleMetricsCalculator.DailyCandle;
import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class TossGeminiDiscordClientsTest {

	/** Response shape from the published Toss spec: `integrated` is null on a holiday. */
	@Test
	void tossTellsAnUnlistedHolidayOnceAndNamesTheDayBefore() {
		RestClient.Builder builder = RestClient.builder().baseUrl("https://toss.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		server.expect(once(), requestTo("https://toss.test/oauth2/token"))
				.andRespond(withSuccess("""
						{"access_token":"t","token_type":"Bearer","expires_in":86400}""", MediaType.APPLICATION_JSON));
		server.expect(once(), requestTo("https://toss.test/api/v1/market-calendar/KR?date=2027-03-05"))
				.andRespond(withSuccess("""
						{"result":{"today":{"date":"2027-03-05","integrated":null},
						 "previousBusinessDay":{"date":"2027-03-04","integrated":{"regularMarket":{}}},
						 "nextBusinessDay":{"date":"2027-03-08","integrated":{"regularMarket":{}}}}}""", MediaType.APPLICATION_JSON));
		server.expect(once(), requestTo("https://toss.test/api/v1/market-calendar/KR?date=2027-03-08"))
				.andRespond(withSuccess("""
						{"result":{"today":{"date":"2027-03-08","integrated":{"regularMarket":{"startTime":"2027-03-08T09:00:00+09:00"}}},
						 "previousBusinessDay":{"date":"2027-03-04","integrated":{"regularMarket":{}}}}}""", MediaType.APPLICATION_JSON));
		server.expect(once(), requestTo("https://toss.test/api/v1/market-calendar/KR?date=2027-03-09"))
				.andRespond(withStatus(HttpStatus.BAD_REQUEST));
		TossInvestClient client = new TossInvestClient(
				new PortfolioProperties.Toss("https://toss.test", "toss-id", "toss-secret"), builder.build(), new InMemoryStore(),
				new IntegrationStatus(), mock(DiscordNotificationSender.class),
				Clock.fixed(ZonedDateTime.parse("2027-03-05T14:00:00+09:00").toInstant(), ZoneOffset.UTC), 0L);

		assertThat(client.krLastBusinessDay(LocalDate.of(2027, 3, 5))).isEqualTo(LocalDate.of(2027, 3, 4));
		assertThat(client.isKrMarketHoliday(LocalDate.of(2027, 3, 5))).isTrue();
		assertThat(client.isKrMarketHoliday(LocalDate.of(2027, 3, 8))).isFalse();
		assertThat(client.krLastBusinessDay(LocalDate.of(2027, 3, 9))).as("unknown, so the calendar decides").isNull();
		server.verify();
	}

	@Test
	void tossIssuesFormTokenParsesCandlesAndAlertsOnceOnForbiddenIp() {
		Clock daytimeKst = Clock.fixed(ZonedDateTime.parse("2026-12-16T14:00:00+09:00").toInstant(), ZoneOffset.UTC);
		InMemoryStore tokenStore = new InMemoryStore();
		IntegrationStatus status = new IntegrationStatus();

		RestClient.Builder discordBuilder = RestClient.builder();
		MockRestServiceServer discordServer = MockRestServiceServer.bindTo(discordBuilder).build();
		discordServer.expect(once(), requestTo("https://discord.com/api/webhooks/123/secret-token"))
				.andExpect(method(HttpMethod.POST))
				.andRespond(withStatus(HttpStatus.NO_CONTENT));

		NotificationLogRepository logRepo = mock(NotificationLogRepository.class);
		when(logRepo.save(any(NotificationLog.class))).thenAnswer(inv -> inv.getArgument(0));
		DiscordNotificationSender discord = new DiscordNotificationSender(
				new PortfolioProperties.Discord("https://discord.com/api/webhooks/123/secret-token", "https://zerojae.cloud/portfolio", true, "", ""),
				discordBuilder.build(), logRepo, status, daytimeKst);

		RestClient.Builder tossBuilder = RestClient.builder().baseUrl("https://toss.test");
		MockRestServiceServer tossServer = MockRestServiceServer.bindTo(tossBuilder).build();
		tossServer.expect(once(), requestTo("https://toss.test/oauth2/token"))
				.andExpect(method(HttpMethod.POST))
				.andExpect(content().string(containsString("grant_type=client_credentials")))
				.andExpect(content().string(containsString("client_id=toss-id")))
				.andRespond(withSuccess("""
						{"access_token":"toss-token-1","token_type":"Bearer","expires_in":86400}""", MediaType.APPLICATION_JSON));
		tossServer.expect(once(), requestTo(startsWith("https://toss.test/api/v1/candles")))
				.andExpect(header("authorization", "Bearer toss-token-1"))
				.andRespond(withSuccess("""
						{"result":{"candles":[
						  {"timestamp":"2026-12-15T00:00:00+09:00","openPrice":"260000","highPrice":"268000","lowPrice":"259000","closePrice":"264500","volume":"812340"}
						]}}""", MediaType.APPLICATION_JSON));
		// Next two calls return 403 -> Discord self-alert must fire ONLY once for the day!
		tossServer.expect(once(), requestTo(startsWith("https://toss.test/api/v1/candles")))
				.andRespond(withStatus(HttpStatus.FORBIDDEN));
		tossServer.expect(once(), requestTo(startsWith("https://toss.test/api/v1/candles")))
				.andRespond(withStatus(HttpStatus.FORBIDDEN));

		TossInvestClient client = new TossInvestClient(
				new PortfolioProperties.Toss("https://toss.test", "toss-id", "toss-secret"),
				tossBuilder.build(), tokenStore, status, discord, daytimeKst, 0L);

		List<DailyCandle> candles = client.fetchDailyCandles("005380", 60);
		assertThat(candles).hasSize(1);
		assertThat(candles.get(0).close()).isEqualByComparingTo("264500");

		org.assertj.core.api.Assertions.assertThatThrownBy(() -> client.fetchDailyCandles("005380", 60))
				.hasMessageContaining("403");
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> client.fetchDailyCandles("005380", 60))
				.hasMessageContaining("403");

		tossServer.verify();
		discordServer.verify(); // proved Discord alert sent once, not twice
	}

	@Test
	void geminiSendsApiKeyInHeaderAndParsesStructuredReportJson() {
		RestClient.Builder builder = RestClient.builder().baseUrl("https://gemini.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		server.expect(once(), requestTo("https://gemini.test/v1beta/models/gemini-2.5-flash:generateContent"))
				.andExpect(method(HttpMethod.POST))
				.andExpect(header("x-goog-api-key", "gemini-secret-key"))
				.andRespond(withSuccess("""
						{
						  "candidates": [{
						    "content": {
						      "parts": [{
						        "text": "```json\\n{\\"headline\\":\\"미국 비중 70% 편중 점검\\",\\"overallSummary\\":\\"요약입니다.\\",\\"marketContext\\":\\"시장 안정\\",\\"riskAlerts\\":[{\\"severity\\":\\"MEDIUM\\",\\"title\\":\\"지역 편중\\",\\"detail\\":\\"미국 ETF 비중 높음\\"}],\\"holdingAnalyses\\":[{\\"symbol\\":\\"360750\\",\\"name\\":\\"TIGER 미국S&P500\\",\\"stance\\":\\"양호\\",\\"summary\\":\\"추세 양호\\",\\"watchPoint\\":\\"환율 변동\\"}],\\"actionChecklist\\":[\\"채권 비중 점검\\"]}\\n```"
						      }]
						    }
						  }]
						}""", MediaType.APPLICATION_JSON));

		GeminiReportClient client = new GeminiReportClient(
				PortfolioProperties.Gemini.of("https://gemini.test", "gemini-secret-key", "gemini-2.5-flash", Duration.ofSeconds(10)),
				builder.build(), new IntegrationStatus());

		StructuredReportContent report = client.generateReport(ReportType.ON_DEMAND, "{\"holdings\":[]}");
		assertThat(report.headline()).isEqualTo("미국 비중 70% 편중 점검");
		assertThat(report.riskAlerts()).hasSize(1);
		assertThat(report.holdingAnalyses()).hasSize(1);
		assertThat(report.actionChecklist()).containsExactly("채권 비중 점검");
		server.verify();
	}

	@Test
	void geminiReadsHoldingsImageAndFallsBackToFlashLite() {
		RestClient.Builder builder = RestClient.builder().baseUrl("https://gemini.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		server.expect(once(), requestTo("https://gemini.test/v1beta/models/gemini-flash-latest:generateContent"))
				.andExpect(content().string(containsString("\"inlineData\"")))
				.andExpect(content().string(containsString("/9j/AA==")))
				.andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
		server.expect(once(), requestTo("https://gemini.test/v1beta/models/gemini-flash-lite-latest:generateContent"))
				.andRespond(withSuccess("""
						{"candidates":[{"content":{"parts":[{"text":"{\\"holdings\\":[]}"}]}}]}""", MediaType.APPLICATION_JSON));

		GeminiReportClient client = new GeminiReportClient(
				PortfolioProperties.Gemini.of("https://gemini.test", "gemini-secret-key", "gemini-flash-latest", Duration.ofSeconds(10)),
				builder.build(), new IntegrationStatus());

		assertThat(client.readHoldingsImage("/9j/AA==")).isEqualTo("{\"holdings\":[]}");
		server.verify();
	}

	@Test
	void morningBriefTriesTheFreeKeyFirstThenThePaidKeyWhileOtherReportsStayPaid() {
		RestClient.Builder builder = RestClient.builder().baseUrl("https://gemini.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		String url = "https://gemini.test/v1beta/models/gemini-flash-latest:generateContent";
		String answer = """
				{"candidates":[{"content":{"parts":[{"text":"{\\"headline\\":\\"제목\\"}"}]}}]}""";
		server.expect(once(), requestTo(url)).andExpect(header("x-goog-api-key", "free-key"))
				.andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
		server.expect(once(), requestTo(url)).andExpect(header("x-goog-api-key", "paid-key"))
				.andRespond(withSuccess(answer, MediaType.APPLICATION_JSON));
		server.expect(once(), requestTo(url)).andExpect(header("x-goog-api-key", "paid-key"))
				.andRespond(withSuccess(answer, MediaType.APPLICATION_JSON));
		GeminiReportClient client = new GeminiReportClient(
				new PortfolioProperties.Gemini("https://gemini.test", "paid-key", "free-key", "gemini-flash-latest", "", Duration.ofSeconds(10)),
				builder.build(), new IntegrationStatus());

		assertThat(client.generateReport(ReportType.MORNING_BRIEF, "{}").headline()).isEqualTo("제목");
		client.generateReport(ReportType.DAILY_BRIEF, "{}");
		server.verify();
	}

	@Test
	void alexWritesWithTheFreeKeyFirstAndThenWithinItsOwnBudget() {
		RestClient.Builder builder = RestClient.builder().baseUrl("https://gemini.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		String primaryUrl = "https://gemini.test/v1beta/models/gemini-flash-latest:generateContent";
		String liteUrl = "https://gemini.test/v1beta/models/gemini-flash-lite-latest:generateContent";
		for (int i = 0; i < 2; i++) {
			server.expect(once(), requestTo(primaryUrl)).andExpect(header("x-goog-api-key", "free-key"))
					.andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
			server.expect(once(), requestTo(liteUrl)).andExpect(header("x-goog-api-key", "free-key"))
					.andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
		}
		AiUsageService usage = mock(AiUsageService.class);
		doThrow(new IllegalStateException("예산")).when(usage).requireBudget(AiUsageService.ALEX);
		GeminiReportClient client = new GeminiReportClient(
				new PortfolioProperties.Gemini("https://gemini.test", "paid-key", "free-key", "gemini-flash-latest", "", Duration.ofSeconds(10)),
				builder.build(), new IntegrationStatus(), usage, 0L);

		// Two calls, both try free key (primary -> flash-lite) and stop before the paid key.
		for (int i = 0; i < 2; i++) {
			org.assertj.core.api.Assertions.assertThatThrownBy(() -> client.writeForAlex("", "{}", false)).hasMessage("예산");
		}
		server.verify();
	}

	@Test
	void geminiSelfHeals404ByDiscoveringAvailableFlashModelViaListModels() {
		RestClient.Builder builder = RestClient.builder().baseUrl("https://gemini.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		// 1. Configured/retired model returns 404
		server.expect(once(), requestTo("https://gemini.test/v1beta/models/retired-model:generateContent"))
				.andRespond(withStatus(HttpStatus.NOT_FOUND)
						.contentType(MediaType.APPLICATION_JSON)
						.body("{\"error\":{\"code\":404,\"message\":\"models/retired-model is not found\"}}"));
		// 2. Client queries GET /v1beta/models and picks active flash model (ignoring embedding/tts models)
		server.expect(once(), requestTo("https://gemini.test/v1beta/models"))
				.andExpect(method(HttpMethod.GET))
				.andExpect(header("x-goog-api-key", "gemini-secret-key"))
				.andRespond(withSuccess("""
						{
						  "models": [
						    {"name":"models/gemini-embedding-001","supportedGenerationMethods":["embedContent"]},
						    {"name":"models/gemini-2.5-flash-tts","supportedGenerationMethods":["generateContent"]},
						    {"name":"models/gemini-3.8-flash","supportedGenerationMethods":["generateContent","countTokens"]}
						  ]
						}""", MediaType.APPLICATION_JSON));
		// 3. Retries immediately with discovered gemini-3.8-flash
		server.expect(once(), requestTo("https://gemini.test/v1beta/models/gemini-3.8-flash:generateContent"))
				.andExpect(method(HttpMethod.POST))
				.andRespond(withSuccess("""
						{"candidates":[{"content":{"parts":[{"text":"{\\"headline\\":\\"자동 탐색 성공\\",\\"overallSummary\\":\\"정상\\"}"}]}}]}""",
						MediaType.APPLICATION_JSON));

		GeminiReportClient client = new GeminiReportClient(
				PortfolioProperties.Gemini.of("https://gemini.test", "gemini-secret-key", "models/retired-model", Duration.ofSeconds(10)),
				builder.build(), new IntegrationStatus());

		StructuredReportContent report = client.generateReport(ReportType.ON_DEMAND, "{}");
		assertThat(report.headline()).isEqualTo("자동 탐색 성공");
		assertThat(client.modelName()).isEqualTo("gemini-3.8-flash");
		server.verify();
	}

	@Test
	void geminiRetriesAndFailsOverToAlternateFlashLiteModelOn503HighDemand() {
		RestClient.Builder builder = RestClient.builder().baseUrl("https://gemini.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		// 1st attempt on gemini-flash-latest -> 503 high demand
		server.expect(once(), requestTo("https://gemini.test/v1beta/models/gemini-flash-latest:generateContent"))
				.andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE)
						.contentType(MediaType.APPLICATION_JSON)
						.body("{\"error\":{\"code\":503,\"message\":\"This model is currently experiencing high demand.\"}}"));
		// 2nd attempt (retry after backoff) on gemini-flash-latest -> still 503
		server.expect(once(), requestTo("https://gemini.test/v1beta/models/gemini-flash-latest:generateContent"))
				.andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE)
						.contentType(MediaType.APPLICATION_JSON)
						.body("{\"error\":{\"code\":503,\"message\":\"This model is currently experiencing high demand.\"}}"));
		// 3rd: queries ListModels and fails over to gemini-flash-lite-latest -> 200 OK
		server.expect(once(), requestTo("https://gemini.test/v1beta/models"))
				.andRespond(withSuccess("""
						{
						  "models": [
						    {"name":"models/gemini-flash-latest","supportedGenerationMethods":["generateContent"]},
						    {"name":"models/gemini-flash-lite-latest","supportedGenerationMethods":["generateContent"]}
						  ]
						}""", MediaType.APPLICATION_JSON));
		server.expect(once(), requestTo("https://gemini.test/v1beta/models/gemini-flash-lite-latest:generateContent"))
				.andRespond(withSuccess("""
						{"candidates":[{"content":{"parts":[{"text":"{\\"headline\\":\\"우회 성공\\",\\"overallSummary\\":\\"대체 모델 생성\\"}"}]}}]}""",
						MediaType.APPLICATION_JSON));

		GeminiReportClient client = new GeminiReportClient(
				PortfolioProperties.Gemini.of("https://gemini.test", "gemini-secret-key", "gemini-flash-latest", Duration.ofSeconds(10)),
				builder.build(), new IntegrationStatus(), 0L);

		GeminiReportClient.GeneratedReport generated = client.generateReportWithMeta(ReportType.ON_DEMAND, "{}");
		assertThat(generated.modelUsed()).isEqualTo("gemini-flash-lite-latest");
		assertThat(generated.content().headline()).isEqualTo("우회 성공");
		// Primary model stays gemini-flash-latest for future runs after temporary 503 spike subsides
		assertThat(client.modelName()).isEqualTo("gemini-flash-latest");
		server.verify();
	}

	@Test
	void discordSuppressesQuietHoursUnlessBypassedAndRedactsWebhookUrls() {
		// 00:30 KST = quiet hours
		Clock quietNightKst = Clock.fixed(ZonedDateTime.parse("2026-12-16T00:30:00+09:00").toInstant(), ZoneOffset.UTC);
		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		// Only the bypassed TEST send should reach Discord
		server.expect(once(), requestTo("https://discord.com/api/webhooks/999/top-secret"))
				.andRespond(withStatus(HttpStatus.NO_CONTENT));

		NotificationLogRepository logRepo = mock(NotificationLogRepository.class);
		when(logRepo.save(any(NotificationLog.class))).thenAnswer(inv -> inv.getArgument(0));
		DiscordNotificationSender sender = new DiscordNotificationSender(
				new PortfolioProperties.Discord("https://discord.com/api/webhooks/999/top-secret", "", true, "", ""),
				builder.build(), logRepo, new IntegrationStatus(), quietNightKst);

		NotificationLog suppressed = sender.send(new DiscordNotificationSender.DiscordEmbedMessage(
				EventType.ALERT_RULE, 1L, null, "야간 시세 알림", "본문", DiscordNotificationSender.COLOR_LOSS_BLUE, List.of()), false);
		assertThat(suppressed.getStatus()).isEqualTo(DeliveryStatus.SUPPRESSED);

		NotificationLog sent = sender.send(new DiscordNotificationSender.DiscordEmbedMessage(
				EventType.TEST, null, null, "테스트 발송", "본문", DiscordNotificationSender.COLOR_REPORT_EMERALD, List.of()), true);
		assertThat(sent.getStatus()).isEqualTo(DeliveryStatus.SENT);

		assertThat(DiscordNotificationSender.redactWebhook("POST https://discord.com/api/webhooks/999/top-secret failed"))
				.doesNotContain("top-secret");
		server.verify();
	}

	@Test
	void quietHoursStartAtMidnightAndLastLongerOnWeekends() {
		// 1 January 2027 is a Friday.
		List<String> times = List.of("2026-12-31T23:59", "2027-01-01T00:00", "2027-01-01T06:59", "2027-01-01T07:00",
				"2027-01-02T09:29", "2027-01-02T09:30", "2027-01-03T07:05", "2027-01-04T07:05");
		assertThat(times).filteredOn(time -> DiscordNotificationSender.isQuietHours(ZonedDateTime.parse(time + ":00+09:00").toInstant()))
				.containsExactly("2027-01-01T00:00", "2027-01-01T06:59", "2027-01-02T09:29", "2027-01-03T07:05");
	}

	@Test
	void discordSplitsLongMessagesAndWaitsOutTheRateLimit() {
		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		String url = "https://discord.com/api/webhooks/999/x";
		server.expect(once(), requestTo(url)).andExpect(content().string(containsString("제목 (1/2)")))
				.andExpect(content().string(containsString("\"종목 20\"")))
				.andRespond(withStatus(HttpStatus.NO_CONTENT));
		server.expect(once(), requestTo(url)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "0"));
		server.expect(once(), requestTo(url)).andExpect(content().string(containsString("제목 (2/2)")))
				.andExpect(content().string(containsString("\"종목 25\"")))
				.andRespond(withStatus(HttpStatus.NO_CONTENT));
		NotificationLogRepository logs = mock(NotificationLogRepository.class);
		when(logs.save(any(NotificationLog.class))).thenAnswer(call -> call.getArgument(0));
		DiscordNotificationSender sender = new DiscordNotificationSender(
				new PortfolioProperties.Discord(url, "", true, "", ""), builder.build(), logs, new IntegrationStatus(), Clock.systemUTC());

		NotificationLog sent = sender.send(discordMessage(25, "값"), true);

		assertThat(sent.getStatus()).isEqualTo(DeliveryStatus.SENT);
		server.verify();
		assertThat(sender.buildPayloads(discordMessage(20, "값"), Instant.EPOCH)).hasSize(1);
		// Too long rather than too many: about 900 characters each, 5,500 per message.
		assertThat(sender.buildPayloads(discordMessage(8, "가".repeat(900)), Instant.EPOCH)).hasSize(2);
	}

	private static DiscordNotificationSender.DiscordEmbedMessage discordMessage(int fields, String value) {
		return new DiscordNotificationSender.DiscordEmbedMessage(EventType.ALERT_RULE, null, null, "제목", "본문", 0,
				java.util.stream.IntStream.rangeClosed(1, fields)
						.mapToObj(i -> new DiscordNotificationSender.EmbedField("종목 " + i, value, false)).toList());
	}

	@Test
	void marketResearchGoesToItsOwnChannelOnlyWhenOneIsSet() {
		String main = "https://discord.com/api/webhooks/1/main";
		String market = "https://discord.com/api/webhooks/2/market";
		NotificationLogRepository logs = mock(NotificationLogRepository.class);
		when(logs.save(any(NotificationLog.class))).thenAnswer(call -> call.getArgument(0));
		for (String setting : List.of(market, "")) {
			RestClient.Builder builder = RestClient.builder();
			MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
			server.expect(once(), requestTo(setting.isEmpty() ? main : market)).andRespond(withStatus(HttpStatus.NO_CONTENT));
			server.expect(once(), requestTo(main)).andRespond(withStatus(HttpStatus.NO_CONTENT));
			DiscordNotificationSender sender = new DiscordNotificationSender(
					new PortfolioProperties.Discord(main, "", true, setting, ""), builder.build(), logs, new IntegrationStatus(), Clock.systemUTC());

			for (boolean marketResearch : new boolean[] {true, false}) {
				assertThat(sender.send(new DiscordNotificationSender.DiscordEmbedMessage(EventType.DAILY_BRIEF, null, null,
						"제목", "본문", 0, List.of(), marketResearch), true).getStatus()).isEqualTo(DeliveryStatus.SENT);
			}
			server.verify();
		}
	}

	@Test
	void schedulesAndFilingsGoToTheEventChannelAndATestGoesToAll() {
		String main = "https://discord.com/api/webhooks/1/main";
		String market = "https://discord.com/api/webhooks/2/market";
		String event = "https://discord.com/api/webhooks/3/event";
		NotificationLogRepository logs = mock(NotificationLogRepository.class);
		when(logs.save(any(NotificationLog.class))).thenAnswer(call -> call.getArgument(0));
		for (String setting : List.of(event, "")) {
			String target = setting.isEmpty() ? main : event;
			RestClient.Builder builder = RestClient.builder();
			MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
			for (String url : setting.isEmpty() ? List.of(target, target, main, main, market) : List.of(target, target, main, main, market, event)) {
				server.expect(once(), requestTo(url)).andRespond(withStatus(HttpStatus.NO_CONTENT));
			}
			DiscordNotificationSender sender = new DiscordNotificationSender(
					new PortfolioProperties.Discord(main, "", true, market, setting), builder.build(), logs, new IntegrationStatus(), Clock.systemUTC());

			for (EventType type : List.of(EventType.STOCK_SCHEDULE, EventType.STOCK_FILING, EventType.STOCK_MOVE, EventType.TEST)) {
				assertThat(sender.send(new DiscordNotificationSender.DiscordEmbedMessage(type, null, null,
						"제목", "본문", 0, List.of()), true).getStatus()).as(type.name()).isEqualTo(DeliveryStatus.SENT);
			}
			server.verify();
		}
	}

	@Test
	void discordAllowsMorningCommuteBriefingAt0745Kst() {
		Clock morningKst = Clock.fixed(ZonedDateTime.parse("2026-12-16T07:45:00+09:00").toInstant(), ZoneOffset.UTC);
		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		server.expect(once(), requestTo("https://discord.com/api/webhooks/999/morning-secret"))
				.andRespond(withStatus(HttpStatus.NO_CONTENT));

		NotificationLogRepository logRepo = mock(NotificationLogRepository.class);
		when(logRepo.save(any(NotificationLog.class))).thenAnswer(inv -> inv.getArgument(0));
		DiscordNotificationSender sender = new DiscordNotificationSender(
				new PortfolioProperties.Discord("https://discord.com/api/webhooks/999/morning-secret", "", true, "", ""),
				builder.build(), logRepo, new IntegrationStatus(), morningKst);

		NotificationLog sent = sender.send(new DiscordNotificationSender.DiscordEmbedMessage(
				EventType.MORNING_BRIEF, null, null, "출근길 모닝 브리핑", "미국장 요약", DiscordNotificationSender.COLOR_MORNING_CYAN, List.of()), false);
		assertThat(sent.getStatus()).isEqualTo(DeliveryStatus.SENT);
		server.verify();
	}

	@Test
	void geminiAdvisorGeneratesMultiTurnCoachingAdviceWithContext() {
		RestClient.Builder builder = RestClient.builder().baseUrl("https://gemini.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		server.expect(once(), requestTo("https://gemini.test/v1beta/models/gemini-flash-latest:generateContent"))
				.andExpect(method(HttpMethod.POST))
				.andExpect(header("x-goog-api-key", "gemini-secret-key"))
				.andExpect(content().string(containsString("현대차")))
				.andExpect(content().string(containsString("추가매수")))
				.andRespond(withSuccess("""
						{
						  "candidates": [{
						    "content": {
						      "parts": [{
						        "text": "### 핵심 한 줄 결론\\n현대차 손절 대신 신규 적립금으로 미국 ETF와 안전자산 균형을 맞추는 전략이 유리합니다."
						      }]
						    }
						  }]
						}""", MediaType.APPLICATION_JSON));

		GeminiReportClient client = new GeminiReportClient(
				PortfolioProperties.Gemini.of("https://gemini.test", "gemini-secret-key", "gemini-flash-latest", Duration.ofSeconds(10)),
				builder.build(), new IntegrationStatus(), 0L);

		GeminiReportClient.GeneratedAdvice advice = client.generateAdvisorAdvice(
				"{\"holdings\":[{\"name\":\"현대차\",\"returnPct\":-53.08}]}",
				List.of(
						new GeminiReportClient.ChatTurn("USER", "내 계좌 상태 어때?"),
						new GeminiReportClient.ChatTurn("ASSISTANT", "미국 비중과 현대차 손실폭을 점검해야 합니다.")),
				"현대차 추가매수 해야 할까요?");

		assertThat(advice.modelUsed()).isEqualTo("gemini-flash-latest");
		assertThat(advice.markdown()).contains("핵심 한 줄 결론");
		server.verify();
	}

	@Test
	void geminiParsesOctetStreamJsonAndFailsOverOnEmptyOctetStreamResponse() {
		RestClient.Builder builder = RestClient.builder().baseUrl("https://gemini.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

		// Case 1: valid JSON delivered with application/octet-stream (or missing Content-Type)
		server.expect(once(), requestTo("https://gemini.test/v1beta/models/gemini-flash-latest:generateContent"))
				.andExpect(header("Accept", "application/json"))
				.andRespond(withSuccess("""
						{"candidates":[{"content":{"parts":[{"text":"{\\"headline\\":\\"옥텟스트림 파싱 성공\\",\\"overallSummary\\":\\"정상\\"}"}]}}]}""",
						MediaType.APPLICATION_OCTET_STREAM));

		// Case 2: empty octet-stream response twice -> fails over to alternate Flash Lite model
		server.expect(once(), requestTo("https://gemini.test/v1beta/models/gemini-flash-latest:generateContent"))
				.andRespond(withSuccess("", MediaType.APPLICATION_OCTET_STREAM));
		server.expect(once(), requestTo("https://gemini.test/v1beta/models/gemini-flash-latest:generateContent"))
				.andRespond(withSuccess("", MediaType.APPLICATION_OCTET_STREAM));
		server.expect(once(), requestTo("https://gemini.test/v1beta/models"))
				.andRespond(withSuccess("""
						{"models":[{"name":"models/gemini-flash-lite-latest","supportedGenerationMethods":["generateContent"]}]}""",
						MediaType.APPLICATION_OCTET_STREAM));
		server.expect(once(), requestTo("https://gemini.test/v1beta/models/gemini-flash-lite-latest:generateContent"))
				.andRespond(withSuccess("""
						{"candidates":[{"content":{"parts":[{"text":"{\\"headline\\":\\"빈 응답 우회 성공\\",\\"overallSummary\\":\\"정상\\"}"}]}}]}""",
						MediaType.APPLICATION_JSON));

		GeminiReportClient client = new GeminiReportClient(
				PortfolioProperties.Gemini.of("https://gemini.test", "gemini-secret-key", "gemini-flash-latest", Duration.ofSeconds(10)),
				builder.build(), new IntegrationStatus(), 0L);

		StructuredReportContent first = client.generateReport(ReportType.MORNING_BRIEF, "{}");
		assertThat(first.headline()).isEqualTo("옥텟스트림 파싱 성공");

		GeminiReportClient.GeneratedReport second = client.generateReportWithMeta(ReportType.MORNING_BRIEF, "{}");
		assertThat(second.modelUsed()).isEqualTo("gemini-flash-lite-latest");
		assertThat(second.content().headline()).isEqualTo("빈 응답 우회 성공");
		server.verify();
	}

	@Test
	void geminiHybridAdvisorTriesProModelFirstThenFallsBackToFlashOn429() {
		RestClient.Builder builder = RestClient.builder().baseUrl("https://gemini.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

		server.expect(once(), requestTo("https://gemini.test/v1beta/models/gemini-2.5-pro:generateContent"))
				.andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
						.contentType(MediaType.APPLICATION_JSON)
						.body("{\"error\":{\"code\":429,\"message\":\"Quota exceeded\"}}"));
		// Immediately falls back to base Flash model without an extra ListModels roundtrip
		server.expect(once(), requestTo("https://gemini.test/v1beta/models/gemini-flash-latest:generateContent"))
				.andRespond(withSuccess("""
						{"candidates":[{"content":{"parts":[{"text":"### 코치 결론\\nFlash 폴백 성공"}]}}]}""",
						MediaType.APPLICATION_JSON));

		GeminiReportClient client = new GeminiReportClient(
				new PortfolioProperties.Gemini("https://gemini.test", "gemini-secret-key", "", "gemini-flash-latest", "gemini-2.5-pro", Duration.ofSeconds(10)),
				builder.build(), new IntegrationStatus(), 0L);

		GeminiReportClient.GeneratedAdvice advice = client.generateAdvisorAdvice("{}", List.of(), "리밸런싱 조언해줘");
		assertThat(advice.modelUsed()).isEqualTo("gemini-flash-latest");
		assertThat(advice.markdown()).contains("Flash 폴백 성공");
		server.verify();
	}

	@Test
	void geminiFailsOverImmediatelyWhenResponseStreamTimesOutMidRead() {
		RestClient.Builder builder = RestClient.builder().baseUrl("https://gemini.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

		org.springframework.test.web.client.ResponseCreator streamTimeout = request -> new ClientHttpResponse() {
			@Override
			public org.springframework.http.HttpStatusCode getStatusCode() {
				return HttpStatus.OK;
			}

			@Override
			public String getStatusText() {
				return "OK";
			}

			@Override
			public void close() {
			}

			@Override
			public InputStream getBody() {
				return new InputStream() {
					@Override
					public int read() throws IOException {
						throw new SocketTimeoutException("Read timed out");
					}
				};
			}

			@Override
			public HttpHeaders getHeaders() {
				return new HttpHeaders(); // missing Content-Type -> previously triggered octet-stream RestClientException!
			}
		};

		server.expect(once(), requestTo("https://gemini.test/v1beta/models/gemini-flash-latest:generateContent"))
				.andRespond(streamTimeout);
		server.expect(once(), requestTo("https://gemini.test/v1beta/models/gemini-flash-lite-latest:generateContent"))
				.andRespond(withSuccess("""
						{"candidates":[{"content":{"parts":[{"text":"{\\"headline\\":\\"스트림 타임아웃 우회 성공\\",\\"overallSummary\\":\\"정상\\"}"}]}}]}""",
						MediaType.APPLICATION_JSON));

		GeminiReportClient client = new GeminiReportClient(
				PortfolioProperties.Gemini.of("https://gemini.test", "gemini-secret-key", "gemini-flash-latest", Duration.ofSeconds(10)),
				builder.build(), new IntegrationStatus(), 0L);

		GeminiReportClient.GeneratedReport generated = client.generateReportWithMeta(ReportType.DAILY_BRIEF, "{}");
		assertThat(generated.modelUsed()).isEqualTo("gemini-flash-lite-latest");
		assertThat(generated.content().headline()).isEqualTo("스트림 타임아웃 우회 성공");
		server.verify();
	}

	@Test
	void geminiFallsOverWhenRetryAfter503TimesOutBeforeHeaders() {
		RestClient.Builder builder = RestClient.builder().baseUrl("https://gemini.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		String primary = "https://gemini.test/v1beta/models/gemini-flash-latest:generateContent";
		server.expect(once(), requestTo(primary)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
		server.expect(once(), requestTo(primary)).andRespond(request -> {
			throw new HttpTimeoutException("Request cancelled");
		});
		server.expect(once(), requestTo("https://gemini.test/v1beta/models/gemini-flash-lite-latest:generateContent"))
				.andRespond(withSuccess("""
						{"candidates":[{"content":{"parts":[{"text":"{\\"headline\\":\\"대체 모델 성공\\",\\"overallSummary\\":\\"정상\\"}"}]}}]}""",
						MediaType.APPLICATION_JSON));

		GeminiReportClient client = new GeminiReportClient(
				PortfolioProperties.Gemini.of("https://gemini.test", "gemini-secret-key", "gemini-flash-latest", Duration.ofSeconds(10)),
				builder.build(), new IntegrationStatus(), 0L);
		assertThat(client.generateReportWithMeta(ReportType.MORNING_BRIEF, "{}").modelUsed())
				.isEqualTo("gemini-flash-lite-latest");
		server.verify();
	}

	@Test
	void geminiReportRequestIncludesResponseSchemaAndThinkingBudgetOnlyForSupportedModels() {
		Map<String, Object> flash25 = GeminiReportClient.buildReportRequestBody("gemini-2.5-flash", "sys", "user", 1024);
		@SuppressWarnings("unchecked")
		Map<String, Object> flash25Config = (Map<String, Object>) flash25.get("generationConfig");
		assertThat(flash25Config).containsKeys("responseSchema", "maxOutputTokens", "thinkingConfig");
		assertThat(flash25Config.get("thinkingConfig")).isEqualTo(Map.of("thinkingBudget", 1024));

		Map<String, Object> flash20 = GeminiReportClient.buildReportRequestBody("gemini-2.0-flash", "sys", "user", 1024);
		@SuppressWarnings("unchecked")
		Map<String, Object> flash20Config = (Map<String, Object>) flash20.get("generationConfig");
		assertThat(flash20Config).containsKey("responseSchema");
		assertThat(flash20Config).doesNotContainKey("thinkingConfig");
	}

	@Test
	void geminiFailsOverOnTruncatedStructuredJsonAndSkipsThoughtParts() {
		RestClient.Builder builder = RestClient.builder().baseUrl("https://gemini.test");
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		String primary = "https://gemini.test/v1beta/models/gemini-flash-latest:generateContent";
		// Attempt 1 & retry return truncated/invalid structured JSON -> must fail over to discovered alternate model!
		server.expect(once(), requestTo(primary))
				.andRespond(withSuccess("""
						{"candidates":[{"finishReason":"MAX_TOKENS","content":{"parts":[{"text":"{\\"headline\\":\\"잘린 응답"}]}}]}""",
						MediaType.APPLICATION_JSON));
		server.expect(once(), requestTo(primary))
				.andRespond(withSuccess("""
						{"candidates":[{"finishReason":"MAX_TOKENS","content":{"parts":[{"text":"{\\"headline\\":\\"여전히 잘림"}]}}]}""",
						MediaType.APPLICATION_JSON));
		server.expect(once(), requestTo("https://gemini.test/v1beta/models"))
				.andRespond(withSuccess("""
						{"models":[{"name":"models/gemini-flash-lite-latest","supportedGenerationMethods":["generateContent"]}]}""",
						MediaType.APPLICATION_JSON));
		// Alternate model returns a thinking part (thought=true) followed by the real JSON answer part
		server.expect(once(), requestTo("https://gemini.test/v1beta/models/gemini-flash-lite-latest:generateContent"))
				.andRespond(withSuccess("""
						{"candidates":[{"content":{"parts":[
						  {"thought":true,"text":"내부 추론 메모"},
						  {"text":"{\\"headline\\":\\"대체 모델 정상 파싱\\",\\"overallSummary\\":\\"간밤 미국장 핵심만 짚어드릴게요.\\"}"}
						]}}]}""", MediaType.APPLICATION_JSON));

		GeminiReportClient client = new GeminiReportClient(
				PortfolioProperties.Gemini.of("https://gemini.test", "gemini-secret-key", "gemini-flash-latest", Duration.ofSeconds(10)),
				builder.build(), new IntegrationStatus(), 0L);

		GeminiReportClient.GeneratedReport generated = client.generateReportWithMeta(ReportType.DAILY_BRIEF, "{}");
		assertThat(generated.modelUsed()).isEqualTo("gemini-flash-lite-latest");
		assertThat(generated.content().headline()).isEqualTo("대체 모델 정상 파싱");
		assertThat(generated.content().overallSummary()).isEqualTo("간밤 미국장 핵심만 짚어드릴게요.");
		server.verify();
	}

	private static final class InMemoryStore implements KisTokenStore {
		private final Map<String, CachedToken> map = new HashMap<>();

		@Override
		public Optional<CachedToken> find(String provider) {
			return Optional.ofNullable(map.get(provider));
		}

		@Override
		public void save(String provider, CachedToken token) {
			map.put(provider, token);
		}

		@Override
		public void delete(String provider) {
			map.remove(provider);
		}
	}
}
