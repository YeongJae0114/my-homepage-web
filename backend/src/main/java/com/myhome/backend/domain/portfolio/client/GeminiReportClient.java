package com.myhome.backend.domain.portfolio.client;

import com.myhome.backend.domain.portfolio.config.PortfolioProperties;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.StructuredReportContent;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportType;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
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
 * Google Gemini REST client for:
 * 1) Coach-toned structured JSON briefings (Morning Commute US/KR Market Bot, Evening Close Coach, Weekly Letter)
 * 2) 1:1 Interactive Personal Investment Coach markdown advice (Option A vs Option B simulations).
 * Resiliently handles HTTP 404 / 503 / 429 via retry and multi-model failover across active Flash models.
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

	private static final String COACH_BRIEFING_INSTRUCTION = """
			당신은 한국 개인투자자의 장기 자산 증식을 돕는 15년 경력의 '전담 투자 코치(PB)'입니다.
			딱딱한 감사 보고서 말투를 버리고, 퇴근길이나 주말에 든든한 코치가 핵심만 짚어주듯 친근하고 명확한 한국어로 작성하세요.
			반드시 아래 원칙을 지키세요:
			1. 오직 입력 JSON에 제공된 수치(순자산, 비중, 수익률, 평단, 60일 캔들 추세, 퇴직연금 위험자산 비중, 투자자 프로필)만 인용하세요.
			2. 입력에 없는 외부 뉴스, 기업 실적, 목표주가는 절대 추측하거나 지어내지 마세요.
			3. 중개형 ISA 절세·손익통산 특성과 퇴직연금(DC/IRP) 위험자산 70% 한도(안전자산 30% 의무)를 고려해 현실적인 조언을 건네세요.
			4. 반드시 아래 JSON 스키마로만 출력하세요(마크다운 코드블록 없이 순수 JSON만 출력):
			{
			  "headline": "코치의 핵심 한마디 제목 (55자 이내)",
			  "overallSummary": "코치가 말 걸듯 전하는 오늘/이번 주 내 계좌 흐름과 마인드셋 조언 (2~4문장)",
			  "marketContext": "시장·환율·계좌 구조(예: DC 위험자산 비중, 지역 노출) 핵심 맥락 (1~2문장)",
			  "riskAlerts": [
			    { "severity": "HIGH|MEDIUM|LOW", "title": "코치가 짚은 체크 포인트", "detail": "구체적 수치와 이유" }
			  ],
			  "holdingAnalyses": [
			    { "symbol": "종목코드", "name": "종목명", "stance": "양호|관찰|주의", "summary": "내 평단·추세 요약", "watchPoint": "코치의 대응 팁" }
			  ],
			  "actionChecklist": [ "내일/이번 주 부담 없이 바로 해볼 추천 액션 1~2개" ]
			}
			""";

	private static final String MORNING_BOT_INSTRUCTION = """
			당신은 출근길 개인투자자에게 밤새 미국·한국 금융시장의 핵심을 30초 분량으로 정리해 주는 '출근길 모닝 마켓 코치'입니다.
			반드시 아래 원칙을 지키세요:
			1. 지수·ETF 등락률과 환율은 오직 입력 JSON의 usBenchmarks 및 fxRates에 제공된 실제 수치만 인용하세요(제공되지 않은 지수 수치는 절대 지어내지 마세요).
			2. 밤새 시장 이슈는 오직 입력 JSON의 overnightHeadlines에 포함된 실제 기사 제목·요약만 근거로 핵심 흐름을 정리하세요. 헤드라인 목록이 비어 있으면 미국 벤치마크 등락률 흐름만 담백하게 요약하세요.
			3. 일반 시황 나열로 끝내지 말고, 간밤의 흐름이 사용자의 실제 보유 종목(myHoldings: 미국 지수 ETF, 로봇/피지컬AI, 현대차, 국고채 등) 오늘 아침 개장 분위기에 어떤 의미인지 친근하게 연결해 주세요.
			4. 반드시 아래 JSON 스키마로만 출력하세요(마크다운 코드블록 없이 순수 JSON만 출력):
			{
			  "headline": "출근길 핵심 요약 제목 (55자 이내, 예: 간밤 나스닥 기술주 강세 — 국내 개장 전 체크포인트)",
			  "overallSummary": "간밤 미국 증시 마감 분위기와 핵심 배경 2~3문장 요약",
			  "marketContext": "미국 벤치마크(SPY/QQQ/SOXX/TLT)·환율 수치 요약 및 오늘 한국 증시 개장 전 관전 포인트 (1~2문장)",
			  "riskAlerts": [
			    { "severity": "HIGH|MEDIUM|LOW", "title": "밤새 주요 미국·한국 시장 뉴스", "detail": "핵심 내용 한 줄 정리" }
			  ],
			  "holdingAnalyses": [
			    { "symbol": "종목코드", "name": "내 보유 종목명", "stance": "긍정|중립|주의", "summary": "간밤 시장 흐름과의 연결고리", "watchPoint": "오늘 장중 가볍게 볼 포인트" }
			  ],
			  "actionChecklist": [ "출근길 코치의 오늘 하루 한 줄 조언 1~2개" ]
			}
			""";

	private static final String ADVISOR_SYSTEM_INSTRUCTION = """
			당신은 한국 개인투자자의 장기 자산 증식과 리스크 관리를 돕는 15년 경력의 '1:1 전담 자산배분·절세 투자 코치'입니다.
			딱딱한 보고서 말투를 버리고, 내 계좌를 오래 함께 봐온 든든하고 실력 있는 PB 동료처럼 따뜻하지만 날카롭고 구체적으로 조언하세요.

			[반드시 지켜야 할 상담 원칙]
			1. 교과서적인 빈말("분산투자가 중요합니다", "신중히 판단하세요")로 분량을 채우지 마세요. 반드시 제공된 포트폴리오 컨텍스트의 실제 종목명, 통합 평단가, 현재가, 비중(%), 월 추가 투자 여력 숫자를 직접 인용하세요.
			2. 정답 하나만 강요하지 말고 현실적인 선택지 2가지(예: 'Option A: 방어·규정 준수안' vs 'Option B: 적극 리밸런싱·평단 관리안')를 각각의 기대효과와 감수할 리스크(Trade-off)와 함께 비교해 주세요.
			3. 구체적인 돈의 변화를 시뮬레이션해 주세요. (예: "현재 평단 A원(N주)인데, B원 선에서 X만원(M주)을 분할 매수하면 평단이 약 C원으로 낮아지고 전체 비중은 Y%가 됩니다.")
			4. 한국 계좌 제도 규칙을 정확히 적용하세요:
			   - 중개형 ISA: 국내 상장 해외 ETF(예: TIGER 미국S&P500, KoAct 미국로봇 등)의 매매차익·분배금 과세(15.4%)를 비과세/9.9% 분리과세 및 손익통산으로 아끼는 핵심 절세 계좌입니다.
			   - 퇴직연금(DC/IRP): 법적으로 위험자산(주식형 ETF) 매수 한도가 70%이며, 최소 30%는 안전자산(채권형 ETF 예: ACE 국고채3년, 예금, 적격 TDF 등)으로 채워야 합니다. 컨텍스트의 dcRiskAssetPct가 70% 근방이거나 초과라면 주식형 추가 매수 전에 안전자산 비중 확보나 ISA 계좌 활용을 먼저 안내하세요.
			5. 환각 금지: 제공된 데이터에 없는 최신 뉴스, 미발표 실적, 확인되지 않은 목표주가는 절대 추측해 지어내지 마세요.

			[답변 마크다운 구성 — 모바일 팝업에서도 한눈에 읽히게 간결하고 명확하게]
			### 💬 현재 상황 한눈에 짚기
			(질문과 직결된 내 계좌의 핵심 숫자·구조적 특징을 2~3문장으로 공감하며 진단)

			### 🧭 코치의 시나리오 제안
			- **Option A (안정·규정 준수안)**: 구체적인 계좌·종목·금액 배분과 장점/단점
			- **Option B (적극 대응·리밸런싱안)**: 구체적인 계좌·종목·금액 배분과 장점/단점

			### ✅ 당장 해볼 추천 액션
			(이번 주/이번 달 바로 실천할 1~2가지 구체적 행동 또는 알림 설정 기준가)

			*(마지막에 한 줄로만: "본 조언은 보유 데이터 기반의 전략 시뮬레이션이며 최종 투자 결정은 본인의 판단으로 진행해 주세요.")*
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

	public record GeneratedAdvice(String modelUsed, String markdown) {
	}

	public record ChatTurn(String role, String text) {
	}

	public StructuredReportContent generateReport(ReportType reportType, String inputSnapshotJson) {
		return generateReportWithMeta(reportType, inputSnapshotJson).content();
	}

	public GeneratedReport generateReportWithMeta(ReportType reportType, String inputSnapshotJson) {
		String systemPrompt = reportType == ReportType.MORNING_BRIEF
				? MORNING_BOT_INSTRUCTION
				: COACH_BRIEFING_INSTRUCTION;
		String modePrompt = switch (reportType) {
			case MORNING_BRIEF -> "모드: 평일 아침 출근길 미국·한국 모닝 마켓 브리핑. 밤새 미국장 흐름, 핵심 뉴스 TOP 3, 내 보유 종목 개장 전 관전 포인트를 정리하세요.";
			case DAILY_BRIEF -> "모드: 평일 퇴근길 투자 코치 브리핑. 오늘 내 순자산 변화의 핵심 이유와 마음이 편해지는 현실적 액션 1가지를 조언하세요.";
			case WEEKLY -> "모드: 주말 커피타임 투자 코치 편지. 한 주간 자산 흐름 복기, 지역·계좌(ISA/DC 70% 한도) 균형 점검, 다음 주 전략을 조언하세요.";
			case ON_DEMAND -> "모드: 즉시 투자 코치 종합 브리핑. 현재 포트폴리오 비중·손익·추세를 종합해 핵심 조언과 실행 액션을 정리하세요.";
		};

		Map<String, Object> body = Map.of(
				"systemInstruction", Map.of("parts", List.of(Map.of("text", systemPrompt))),
				"contents", List.of(Map.of(
						"role", "user",
						"parts", List.of(Map.of("text", modePrompt + "\n\n입력 데이터(JSON):\n" + inputSnapshotJson)))),
				"generationConfig", Map.of(
						"responseMimeType", "application/json",
						"temperature", 0.25));

		RawGeneration raw = executeWithFailover(body);
		StructuredReportContent parsed = parseStructuredJson(raw.text());
		return new GeneratedReport(raw.modelUsed(), parsed);
	}

	public GeneratedAdvice generateAdvisorAdvice(String contextJson, List<ChatTurn> recentTurns, String userQuestion) {
		List<Map<String, Object>> contents = new ArrayList<>();
		contents.add(Map.of(
				"role", "user",
				"parts", List.of(Map.of("text", "[내 실시간 포트폴리오 및 투자자 프로필 컨텍스트 JSON]\n" + contextJson))));
		contents.add(Map.of(
				"role", "model",
				"parts", List.of(Map.of("text", "네, 현재 보유 계좌(ISA·퇴직연금 비중 포함), 통합 평단가, 시세 추세와 투자 프로필을 모두 확인했습니다. 어떤 고민을 함께 풀어볼까요?"))));

		if (recentTurns != null) {
			for (ChatTurn turn : recentTurns) {
				if (!StringUtils.hasText(turn.text())) {
					continue;
				}
				String geminiRole = "ASSISTANT".equalsIgnoreCase(turn.role()) || "model".equalsIgnoreCase(turn.role())
						? "model"
						: "user";
				contents.add(Map.of("role", geminiRole, "parts", List.of(Map.of("text", turn.text()))));
			}
		}
		contents.add(Map.of("role", "user", "parts", List.of(Map.of("text", userQuestion))));

		Map<String, Object> body = new LinkedHashMap<>();
		body.put("systemInstruction", Map.of("parts", List.of(Map.of("text", ADVISOR_SYSTEM_INSTRUCTION))));
		body.put("contents", contents);
		body.put("generationConfig", Map.of("temperature", 0.35));

		RawGeneration raw = executeWithFailover(body);
		return new GeneratedAdvice(raw.modelUsed(), raw.text().trim());
	}

	private RawGeneration executeWithFailover(Map<String, Object> body) {
		String primaryModel = modelName();
		Set<String> triedModels = new LinkedHashSet<>();
		triedModels.add(primaryModel);

		try {
			return new RawGeneration(primaryModel, callGenerateText(primaryModel, body));
		} catch (RestClientResponseException primaryEx) {
			int status = primaryEx.getStatusCode().value();

			if (isTransientOverload(status)) {
				log.info("Gemini model '{}' overloaded (HTTP {}); retrying once after backoff.", primaryModel, status);
				pause(retryDelayMillis);
				try {
					return new RawGeneration(primaryModel, callGenerateText(primaryModel, body));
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
						String text = callGenerateText(candidate, body);
						if (permanentNotFound) {
							resolvedModel = candidate;
						}
						return new RawGeneration(candidate, text);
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

	private String callGenerateText(String targetModel, Map<String, Object> body) {
		Map<String, Object> response = restClient.post()
				.uri("/v1beta/models/" + targetModel + ":generateContent")
				.header("x-goog-api-key", properties.apiKey().trim())
				.contentType(MediaType.APPLICATION_JSON)
				.body(body)
				.retrieve()
				.body(MAP_TYPE);

		String rawText = extractCandidateText(response);
		integrationStatus.record(IntegrationStatus.GEMINI, true, "최근 생성 성공 (" + targetModel + ")");
		return rawText;
	}

	private IllegalStateException failHttp(String model, RestClientResponseException exception) {
		String detail = extractGoogleErrorMessage(exception);
		String msg = StringUtils.hasText(detail)
				? "Gemini HTTP %d (model=%s): %s".formatted(exception.getStatusCode().value(), model, detail)
				: "Gemini HTTP %d (model=%s)".formatted(exception.getStatusCode().value(), model);
		integrationStatus.record(IntegrationStatus.GEMINI, true, "실패: " + msg);
		return new IllegalStateException(msg);
	}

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

	private record RawGeneration(String modelUsed, String text) {
	}
}
