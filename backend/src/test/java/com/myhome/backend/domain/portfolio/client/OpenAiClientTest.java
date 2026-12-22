package com.myhome.backend.domain.portfolio.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.myhome.backend.domain.portfolio.client.GeminiReportClient.ChatTurn;
import com.myhome.backend.domain.portfolio.config.PortfolioProperties;
import com.myhome.backend.domain.portfolio.service.AiUsageService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class OpenAiClientTest {

	private final RestClient.Builder builder = RestClient.builder().baseUrl("https://openai.test");
	private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
	private final AiUsageService usage = mock(AiUsageService.class);
	private final OpenAiClient client = new OpenAiClient(
			new PortfolioProperties.OpenAi("https://openai.test", "test-key", "", "", null),
			builder.build(), new IntegrationStatus(), usage);

	@Test
	void sendsHistoryWithoutStorageAndRecordsUsage() {
		server.expect(requestTo("https://openai.test/v1/responses"))
				.andExpect(header("Authorization", "Bearer test-key"))
				.andExpect(jsonPath("$.model").value("gpt-6.2-sol"))
				.andExpect(jsonPath("$.store").value(false))
				.andExpect(jsonPath("$.input[1].role").value("assistant"))
				.andExpect(jsonPath("$.input[2].content").value("새 질문"))
				.andRespond(withSuccess("""
						{"status":"completed","output":[{"type":"reasoning","summary":[]},
						 {"type":"message","content":[{"type":"output_text","text":"답변"}]}],
						 "usage":{"input_tokens":100,"input_tokens_details":{"cached_tokens":20},"output_tokens":50}}""",
						MediaType.APPLICATION_JSON));

		var advice = client.generateAdvisorAdvice("{}", List.of(new ChatTurn("ASSISTANT", "이전 답변")), "새 질문");

		assertThat(advice.markdown()).isEqualTo("답변");
		verify(usage).record("OPENAI", "gpt-6.2-sol", 100, 20, 50);
		server.verify();
	}

	@Test
	void usesLightModelNearTheLimitAndStillRecordsACutOffAnswer() {
		when(usage.isNearLimit("OPENAI")).thenReturn(true);
		server.expect(requestTo("https://openai.test/v1/responses"))
				.andExpect(jsonPath("$.model").value("gpt-6-luna"))
				.andRespond(withSuccess("""
						{"status":"incomplete","output":[],"usage":{"input_tokens":10,"output_tokens":25000}}""",
						MediaType.APPLICATION_JSON));

		assertThatThrownBy(() -> client.generateAdvisorAdvice("{}", List.of(), "질문")).hasMessageContaining("끊겼습니다");
		verify(usage).record("OPENAI", "gpt-6-luna", 10, 0, 25000);
	}

	@Test
	void explainsMissingCreditAndNeverRepeatsTheKeyFromTheErrorBody() {
		server.expect(requestTo("https://openai.test/v1/responses"))
				.andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).contentType(MediaType.APPLICATION_JSON)
						.body("{\"error\":{\"type\":\"insufficient_quota\",\"code\":\"credit_balance_exhausted\"}}"));
		server.expect(requestTo("https://openai.test/v1/responses"))
				.andRespond(withStatus(HttpStatus.UNAUTHORIZED).contentType(MediaType.APPLICATION_JSON)
						.body("{\"error\":{\"message\":\"Incorrect API key provided: test-key\"}}"));

		assertThatThrownBy(() -> client.generateAdvisorAdvice("{}", List.of(), "질문")).hasMessageContaining("크레딧");
		assertThatThrownBy(() -> client.generateAdvisorAdvice("{}", List.of(), "질문"))
				.hasMessageContaining("OPENAI_API_KEY").hasMessageNotContaining("test-key");
	}
}
