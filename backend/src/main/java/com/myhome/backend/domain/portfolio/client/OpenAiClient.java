package com.myhome.backend.domain.portfolio.client;

import com.myhome.backend.domain.portfolio.client.GeminiReportClient.ChatTurn;
import com.myhome.backend.domain.portfolio.client.GeminiReportClient.GeneratedAdvice;
import com.myhome.backend.domain.portfolio.config.PortfolioProperties;
import com.myhome.backend.domain.portfolio.service.AiUsageService;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** OpenAI Responses API client for the investment coach. Billed per token, so it never retries on its own. */
@Component
public class OpenAiClient {

	private static final JsonMapper JSON = JsonMapper.builder().build();
	/** Caps what one answer can cost; reasoning tokens count toward it. */
	private static final int MAX_OUTPUT_TOKENS = 25_000;

	private final PortfolioProperties.OpenAi properties;
	private final RestClient restClient;
	private final IntegrationStatus integrationStatus;
	private final AiUsageService usageService;

	@Autowired
	public OpenAiClient(PortfolioProperties properties, IntegrationStatus integrationStatus, AiUsageService usageService) {
		this(properties.effectiveOpenAi(), RestClient.builder()
				.baseUrl(properties.effectiveOpenAi().effectiveBaseUrl())
				.requestFactory(timeouts(properties.effectiveOpenAi().effectiveTimeout()))
				.build(), integrationStatus, usageService);
	}

	public OpenAiClient(PortfolioProperties.OpenAi properties, RestClient restClient,
			IntegrationStatus integrationStatus, AiUsageService usageService) {
		this.properties = properties;
		this.restClient = restClient;
		this.integrationStatus = integrationStatus;
		this.usageService = usageService;
	}

	public boolean isConfigured() {
		return properties.configured();
	}

	public String modelName() {
		return properties.effectiveModel();
	}

	public GeneratedAdvice generateAdvisorAdvice(String contextJson, List<ChatTurn> recentTurns, String userQuestion) {
		usageService.requireBudget(IntegrationStatus.OPENAI);
		String model = usageService.isNearLimit(IntegrationStatus.OPENAI) ? properties.effectiveLightModel() : properties.effectiveModel();

		List<Map<String, Object>> input = new ArrayList<>();
		input.add(message("user", "[내 실시간 포트폴리오 및 투자자 프로필 컨텍스트 JSON]\n" + contextJson));
		for (ChatTurn turn : recentTurns) {
			if (StringUtils.hasText(turn.text())) {
				input.add(message("ASSISTANT".equalsIgnoreCase(turn.role()) ? "assistant" : "user", turn.text()));
			}
		}
		input.add(message("user", userQuestion));

		try {
			String markdown = send(model, Map.of(
					"model", model,
					"instructions", GeminiReportClient.ADVISOR_SYSTEM_INSTRUCTION,
					"input", input,
					"max_output_tokens", MAX_OUTPUT_TOKENS,
					// The default keeps responses on OpenAI's side for 30 days.
					"store", false));
			integrationStatus.record(IntegrationStatus.OPENAI, true, "최근 생성 성공 (" + model + ")");
			return new GeneratedAdvice(model, markdown);
		} catch (RestClientException exception) {
			throw failed(describe(exception, model), exception);
		} catch (IllegalStateException exception) {
			throw failed(exception.getMessage(), exception);
		}
	}

	private static Map<String, Object> message(String role, String text) {
		return Map.of("role", role, "content", text);
	}

	private String send(String model, Map<String, Object> body) {
		String raw = restClient.post()
				.uri("/v1/responses")
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.apiKey().trim())
				.contentType(MediaType.APPLICATION_JSON)
				.accept(MediaType.APPLICATION_JSON)
				.body(body)
				.retrieve()
				.body(String.class);
		JsonNode response = JSON.readTree(raw == null ? "{}" : raw);

		// Incomplete answers are billed too, so usage is recorded before the content is judged.
		JsonNode usage = response.path("usage");
		usageService.record(IntegrationStatus.OPENAI, model, usage.path("input_tokens").asLong(0),
				usage.path("input_tokens_details").path("cached_tokens").asLong(0), usage.path("output_tokens").asLong(0));

		if ("incomplete".equals(response.path("status").asString(""))) {
			throw new IllegalStateException("GPT 답변이 중간에 끊겼습니다. 질문을 나눠서 다시 시도하세요");
		}
		StringBuilder text = new StringBuilder();
		for (JsonNode item : response.path("output")) {
			for (JsonNode part : item.path("content")) {
				if ("output_text".equals(part.path("type").asString(""))) {
					text.append(part.path("text").asString(""));
				}
			}
		}
		if (text.toString().isBlank()) {
			throw new IllegalStateException("GPT가 답변을 주지 않았습니다. 질문을 바꿔 다시 시도하세요");
		}
		return text.toString().trim();
	}

	private IllegalStateException failed(String message, RuntimeException cause) {
		integrationStatus.record(IntegrationStatus.OPENAI, true, "실패: " + message);
		return new IllegalStateException(message, cause);
	}

	/** Uses only the status and error code: OpenAI's 401 message quotes part of the key. */
	private static String describe(RestClientException exception, String model) {
		if (!(exception instanceof RestClientResponseException response)) {
			return "GPT 응답이 없거나 너무 늦습니다. 잠시 후 다시 시도하세요";
		}
		String code = "";
		String type = "";
		try {
			JsonNode error = JSON.readTree(response.getResponseBodyAsString()).path("error");
			code = error.path("code").asString("");
			type = error.path("type").asString("");
		} catch (RuntimeException ignored) {
			// Not JSON: the status alone decides.
		}
		int status = response.getStatusCode().value();
		if (status == 401) {
			return "OPENAI_API_KEY가 올바르지 않습니다";
		}
		if (status == 404) {
			return "GPT 모델을 사용할 수 없습니다 (" + model + ")";
		}
		if (code.equals("credit_balance_exhausted") || code.endsWith("_limit_exceeded") && !code.equals("rate_limit_exceeded")
				|| type.equals("insufficient_quota")) {
			return "OpenAI 크레딧이나 사용 한도가 부족합니다. OpenAI 결제 화면을 확인하세요";
		}
		if (status == 429 || status == 503) {
			return "GPT 요청이 몰려 있습니다. 잠시 후 다시 시도하세요";
		}
		return "GPT 오류 (HTTP %d)".formatted(status);
	}

	private static JdkClientHttpRequestFactory timeouts(Duration timeout) {
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
				HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
		factory.setReadTimeout(timeout);
		return factory;
	}
}
