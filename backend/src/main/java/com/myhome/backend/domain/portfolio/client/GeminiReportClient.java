package com.myhome.backend.domain.portfolio.client;

import com.myhome.backend.domain.portfolio.config.PortfolioProperties;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.StructuredReportContent;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportType;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Google Gemini REST client for structured JSON investment portfolio reports.
 * Passes the API key strictly via the x-goog-api-key header (never in URLs or logs),
 * enforces an anti-hallucination prompt, and resiliently handles:
 * - HTTP 404 (retired/unknown model) by permanently switching to an active discovered model
 * - HTTP 503 / 429 (temporary high-demand spikes) by retrying with backoff and failing over across
 *   alternate available Flash / Flash-Lite models discovered from GET /v1beta/models.
 */
@Slf4j
@Component
public class GeminiReportClient {

	private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE = new ParameterizedTypeReference<>() {
	};
	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final Set<String> EXCLUDED_MODEL_KEYWORDS = Set.of(
			"tts", "image", "imagen", "embedding", "aqa", "veo", "audio", "live", "robotics", "computer-use", "learnlm");
	private static final int MAX_FALLBACK_MODELS = 3;

	private static final String SYSTEM_INSTRUCTION = """
			당신은 개인 자산 포트폴리오 정량 점검 리포트를 작성하는 분석 도우미입니다.
			반드시 아래 원칙을 지키세요:
			1. 오직 입력 JSON에 제공된 수치(자산 비중, 수익률, 평단 대비 손익, 60일 캔들 지표, 유의사항, 수급)만 인용하세요.
			2. 입력에 없는 뉴스, 기업 실적 발표, 애널리스트 목표주가를 절대 추측하거나 지어내지 마세요.
			3. 직접적인 매수·매도 지시("지금 매수하세요" 등)는 금지하며, 객관적인 리스크·비중 편중·추세 점검 포인트만 한국어로 작성하세요.
			4. 반드시 아래 JSON 스키마 형식으로만 출력하세요(마크다운 코드블록 없이 순수 JSON 객체만 출력):
			{
			  "headline": "한 줄 핵심 요약 (60자 이내)",
			  "overallSummary": "전체 포트폴리오 순자산·수익률·노출 요약 (2~4문장)",
			  "marketContext": "제공된 캔들 추세·환율·수급 데이터 기반 시장 맥락 요약 (1~2문장, 데이터가 없으면 보유 시세 기준 요약)",
			  "riskAlerts": [
			    { "severity": "HIGH|MEDIUM|LOW", "title": "점검 항목 제목", "detail": "구체적 수치 근거 설명" }
			  ],
			  "holdingAnalyses": [
			    { "symbol": "종목코드", "name": "종목명", "stance": "양호|관찰|주의", "summary": "수익률·캔들 지표 요약", "watchPoint": "점검 포인트" }
			  ],
			  "actionChecklist": [ "점검할 실행 체크리스트 항목 1", "항목 2" ]
			}
			""";

	private final PortfolioProperties.Gemini properties;
	private final RestClient restClient;
	private final IntegrationStatus integrationStatus;
	private final long retryDelayMillis;
	private volatile String resolvedModel;

	@Autowired
	public GeminiReportClient(PortfolioProperties properties, IntegrationStatus integrationStatus) {
		this(properties.effectiveGemini(),
				RestClient.builder()
						.baseUrl(properties.effectiveGemini().effectiveBaseUrl())
						.requestFactory(timeouts(properties.effectiveGemini().effectiveTimeout()))
						.build(),
				integrationStatus, 1500L);
	}

	public GeminiReportClient(
			PortfolioProperties.Gemini properties,
			RestClient restClient,
			IntegrationStatus integrationStatus
	) {
		this(properties, restClient, integrationStatus, 0L);
	}

	public GeminiReportClient(
			PortfolioProperties.Gemini properties,
			RestClient restClient,
			IntegrationStatus integrationStatus,
			long retryDelayMillis
	) {
		this.properties = properties;
		this.restClient = restClient;
		this.integrationStatus = integrationStatus;
		this.retryDelayMillis = retryDelayMillis;
	}

	public boolean isConfigured() {
		return properties.configured();
	}

	public String modelName() {
		String active = resolvedModel;
		return StringUtils.hasText(active) ? active : properties.effectiveModel();
	}

	public record GeneratedReport(String modelUsed, StructuredReportContent content) {
	}

	public StructuredReportContent generateReport(ReportType reportType, String inputSnapshotJson) {
		return generateReportWithMeta(reportType, inputSnapshotJson).content();
	}

	public GeneratedReport generateReportWithMeta(ReportType reportType, String inputSnapshotJson) {
		String modePrompt = switch (reportType) {
			case DAILY_BRIEF -> "모드: 장 마감 일일 브리핑. 간결하고 핵심적인 당일 변화와 주의 종목 위주로 작성하세요.";
			case WEEKLY -> "모드: 주간 심층 포트폴리오 리포트. 자산군/지역 쏠림, 60일 추세·낙폭·이격도, 종목별 상세 점검을 포함하세요.";
			case ON_DEMAND -> "모드: 즉시 포트폴리오 종합 진단 리포트. 전체 자산 배분 균형과 보유 종목별 현재 위치·리스크를 균형 있게 분석하세요.";
		};

		Map<String, Object> body = Map.of(
				"systemInstruction", Map.of("parts", List.of(Map.of("text", SYSTEM_INSTRUCTION))),
				"contents", List.of(Map.of(
						"role", "user",
						"parts", List.of(Map.of("text", modePrompt + "\n\n입력 포트폴리오 데이터(JSON):\n" + inputSnapshotJson)))),
				"generationConfig", Map.of(
						"responseMimeType", "application/json",
						"temperature", 0.2));

		String primaryModel = modelName();
		Set<String> triedModels = new LinkedHashSet<>();
		triedModels.add(primaryModel);

		try {
			return new GeneratedReport(primaryModel, callGenerateContent(primaryModel, body));
		} catch (RestClientResponseException primaryEx) {
			int status = primaryEx.getStatusCode().value();

			// Transient overload (503 / 429): retry primary once after brief delay before failing over
			if (isTransientOverload(status)) {
				log.info("Gemini model '{}' overloaded (HTTP {}); retrying once after backoff.", primaryModel, status);
				pause(retryDelayMillis);
				try {
					return new GeneratedReport(primaryModel, callGenerateContent(primaryModel, body));
				} catch (RestClientResponseException retryPrimaryEx) {
					status = retryPrimaryEx.getStatusCode().value();
					primaryEx = retryPrimaryEx;
				}
			}

			if (status == HttpStatus.NOT_FOUND.value() || isTransientOverload(status)) {
				boolean permanentNotFound = status == HttpStatus.NOT_FOUND.value();
				List<String> fallbacks = discoverAvailableModels(triedModels);
				RestClientResponseException lastException = primaryEx;
				String lastModel = primaryModel;

				for (int i = 0; i < Math.min(fallbacks.size(), MAX_FALLBACK_MODELS); i++) {
					String candidate = fallbacks.get(i);
					triedModels.add(candidate);
					lastModel = candidate;
					log.info("Gemini failing over from '{}' (HTTP {}) to alternate model '{}'.", primaryModel, status, candidate);
					if (!permanentNotFound) {
						pause(retryDelayMillis / 2);
					}
					try {
						StructuredReportContent content = callGenerateContent(candidate, body);
						if (permanentNotFound) {
							resolvedModel = candidate;
						}
						return new GeneratedReport(candidate, content);
					} catch (RestClientResponseException candidateEx) {
						lastException = candidateEx;
						int candidateStatus = candidateEx.getStatusCode().value();
						if (candidateStatus != HttpStatus.NOT_FOUND.value() && !isTransientOverload(candidateStatus)) {
							break;
						}
					}
				}
				throw failHttp(lastModel, lastException);
			}

			throw failHttp(primaryModel, primaryEx);
		} catch (RuntimeException exception) {
			integrationStatus.record(IntegrationStatus.GEMINI, true, "실패: " + exception.getMessage());
			throw exception;
		}
	}

	private static boolean isTransientOverload(int status) {
		return status == HttpStatus.SERVICE_UNAVAILABLE.value()
				|| status == HttpStatus.TOO_MANY_REQUESTS.value()
				|| status == HttpStatus.BAD_GATEWAY.value();
	}

	private void pause(long millis) {
		if (millis <= 0) {
			return;
		}
		try {
			Thread.sleep(millis);
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
		}
	}

	private StructuredReportContent callGenerateContent(String targetModel, Map<String, Object> body) {
		Map<String, Object> response = restClient.post()
				.uri("/v1beta/models/" + targetModel + ":generateContent")
				.header("x-goog-api-key", properties.apiKey().trim())
				.contentType(MediaType.APPLICATION_JSON)
				.body(body)
				.retrieve()
				.body(MAP_TYPE);

		String rawJson = extractCandidateText(response);
		StructuredReportContent parsed = parseStructuredJson(rawJson);
		integrationStatus.record(IntegrationStatus.GEMINI, true, "최근 생성 성공 (" + targetModel + ")");
		return parsed;
	}

	private IllegalStateException failHttp(String model, RestClientResponseException exception) {
		String detail = extractGoogleErrorMessage(exception);
		String msg = StringUtils.hasText(detail)
				? "Gemini HTTP %d (model=%s): %s".formatted(exception.getStatusCode().value(), model, detail)
				: "Gemini HTTP %d (model=%s)".formatted(exception.getStatusCode().value(), model);
		integrationStatus.record(IntegrationStatus.GEMINI, true, "실패: " + msg);
		return new IllegalStateException(msg);
	}

	/** Queries GET /v1beta/models to return ranked generateContent-capable Flash/Lite/Gemini models excluding already tried ones. */
	@SuppressWarnings("unchecked")
	List<String> discoverAvailableModels(Set<String> excludedModels) {
		try {
			Map<String, Object> response = restClient.get()
					.uri("/v1beta/models")
					.header("x-goog-api-key", properties.apiKey().trim())
					.retrieve()
					.body(MAP_TYPE);
			if (response == null || !(response.get("models") instanceof List<?> rawList)) {
				return List.of();
			}
			List<String> candidates = new ArrayList<>();
			for (Object item : rawList) {
				if (!(item instanceof Map<?, ?> map)) {
					continue;
				}
				Object nameObj = map.get("name");
				Object methodsObj = map.get("supportedGenerationMethods");
				if (nameObj == null || !(methodsObj instanceof List<?> methods)) {
					continue;
				}
				boolean supportsGenerate = methods.stream().anyMatch(m -> "generateContent".equals(String.valueOf(m)));
				if (!supportsGenerate) {
					continue;
				}
				String id = nameObj.toString().trim();
				if (id.startsWith("models/")) {
					id = id.substring("models/".length());
				}
				String lower = id.toLowerCase(Locale.ROOT);
				if (!lower.startsWith("gemini-") || excludedModels.contains(id)) {
					continue;
				}
				if (EXCLUDED_MODEL_KEYWORDS.stream().anyMatch(lower::contains)) {
					continue;
				}
				candidates.add(id);
			}
			return candidates.stream()
					.sorted(Comparator.comparingInt(GeminiReportClient::scoreModel).thenComparing(Comparator.naturalOrder()).reversed())
					.toList();
		} catch (RuntimeException exception) {
			log.warn("Gemini ListModels fallback discovery failed: {}", exception.getMessage());
			return List.of();
		}
	}

	static int scoreModel(String id) {
		String lower = id.toLowerCase(Locale.ROOT);
		if ("gemini-flash-latest".equals(lower)) {
			return 1000;
		}
		if ("gemini-flash-lite-latest".equals(lower)) {
			return 900;
		}
		int score = 0;
		if (lower.contains("flash") || lower.contains("hydrogen")) {
			score += 500;
		}
		// Keep both standard flash and flash-lite near the top so 503 failover picks a different pool quickly
		if (!lower.contains("lite")) {
			score += 60;
		} else {
			score += 40;
		}
		if (!lower.contains("preview") && !lower.contains("exp")) {
			score += 50;
		}
		if (lower.startsWith("gemini-4")) {
			score += 40;
		} else if (lower.startsWith("gemini-3")) {
			score += 30;
		} else if (lower.startsWith("gemini-2.5")) {
			score += 25;
		} else if (lower.startsWith("gemini-2")) {
			score += 20;
		}
		return score;
	}

	@SuppressWarnings("unchecked")
	private static String extractGoogleErrorMessage(RestClientResponseException exception) {
		try {
			Map<String, Object> body = exception.getResponseBodyAs(MAP_TYPE);
			if (body != null && body.get("error") instanceof Map<?, ?> errMap && errMap.get("message") != null) {
				String msg = errMap.get("message").toString().trim();
				return msg.length() > 160 ? msg.substring(0, 160) + "…" : msg;
			}
		} catch (RuntimeException ignored) {
		}
		return null;
	}

	@SuppressWarnings("unchecked")
	static String extractCandidateText(Map<String, Object> response) {
		if (response == null) {
			throw new IllegalStateException("Gemini 응답이 비어 있습니다");
		}
		Object candidatesObj = response.get("candidates");
		if (!(candidatesObj instanceof List<?> candidates) || candidates.isEmpty()) {
			throw new IllegalStateException("Gemini 응답에 candidates가 없습니다");
		}
		Object first = candidates.get(0);
		if (!(first instanceof Map<?, ?> candMap)) {
			throw new IllegalStateException("Gemini candidate 형식 오류");
		}
		Object contentObj = candMap.get("content");
		if (!(contentObj instanceof Map<?, ?> contentMap)) {
			throw new IllegalStateException("Gemini content가 비어 있습니다");
		}
		Object partsObj = contentMap.get("parts");
		if (!(partsObj instanceof List<?> parts) || parts.isEmpty()) {
			throw new IllegalStateException("Gemini content.parts가 비어 있습니다");
		}
		Object part0 = parts.get(0);
		if (!(part0 instanceof Map<?, ?> partMap) || partMap.get("text") == null) {
			throw new IllegalStateException("Gemini 응답 텍스트가 없습니다");
		}
		return partMap.get("text").toString();
	}

	static StructuredReportContent parseStructuredJson(String raw) {
		String cleaned = stripCodeFence(raw);
		StructuredReportContent parsed = JSON.readValue(cleaned, StructuredReportContent.class);
		if (parsed == null || !StringUtils.hasText(parsed.headline())) {
			throw new IllegalStateException("Gemini 리포트 JSON에 headline이 누락되었습니다");
		}
		return new StructuredReportContent(
				parsed.headline().trim(),
				parsed.overallSummary() == null ? "" : parsed.overallSummary().trim(),
				parsed.marketContext() == null ? "" : parsed.marketContext().trim(),
				parsed.riskAlerts() == null ? List.of() : parsed.riskAlerts(),
				parsed.holdingAnalyses() == null ? List.of() : parsed.holdingAnalyses(),
				parsed.actionChecklist() == null ? List.of() : parsed.actionChecklist());
	}

	private static String stripCodeFence(String text) {
		if (text == null) {
			throw new IllegalStateException("Gemini 응답이 null입니다");
		}
		String trimmed = text.trim();
		if (trimmed.startsWith("```")) {
			int firstNewline = trimmed.indexOf('\n');
			if (firstNewline > 0) {
				trimmed = trimmed.substring(firstNewline + 1);
			}
			if (trimmed.endsWith("```")) {
				trimmed = trimmed.substring(0, trimmed.length() - 3);
			}
		}
		return trimmed.trim();
	}

	private static SimpleClientHttpRequestFactory timeouts(Duration timeout) {
		SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(timeout);
		factory.setReadTimeout(timeout);
		return factory;
	}
}
