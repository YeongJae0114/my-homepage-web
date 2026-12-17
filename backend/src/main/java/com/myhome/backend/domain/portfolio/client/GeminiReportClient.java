package com.myhome.backend.domain.portfolio.client;

import com.myhome.backend.domain.portfolio.config.PortfolioProperties;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.StructuredReportContent;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportType;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.type.TypeReference;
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

	private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
	};
	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final Set<String> EXCLUDED_MODEL_KEYWORDS = Set.of(
			"tts", "image", "imagen", "embedding", "aqa", "veo", "audio", "live", "robotics", "computer-use", "learnlm");
	private static final int MAX_FALLBACK_MODELS = 3;
	private static final Duration TOTAL_FAILOVER_DEADLINE = Duration.ofSeconds(180);

	private static final String COACH_BRIEFING_INSTRUCTION = """
			당신은 경제 용어가 익숙하지 않은 한국 개인투자자를 돕는 15년 경력의 '전담 투자 코치'입니다.
			반드시 아래 원칙을 철저히 지키세요:
			1. [100% 한국어 원칙 — 절대 준수]
			   - 사용자는 영어를 읽지 못합니다. 영어 문장, 영어 뉴스 제목, 영어 약어(Fed, FOMC, CPI, PCE, GDP, ETF 티커 SPY/QQQ/SOXX/TLT, MA20, TWR, XIRR, WSJ, Option A/B 등)를 절대 그대로 쓰지 마세요.
			   - 모든 영문 표현은 쉬운 한국어로 바꿔 쓰세요: 예) Fed→미국 중앙은행(연준), CPI/PCE→미국 물가 지표, MA20 이격도→최근 20일 평균가 대비 차이, WSJ→월스트리트저널, Option A/B→선택지 1안/2안. (단, 보유 상품명 자체에 들어간 'S&P500', 'TIGER', 'ISA', 'DC' 정도만 최소한으로 허용하되 뜻이 헷갈리면 괄호로 쉬운 한국어 설명을 덧붙이세요.)
			2. [사실 기반(환각 금지)] 오직 입력 JSON의 수치(krBenchmarks 코스피200·코스닥150, 순자산, 비중, 평단, 60일 추세, dcRiskSummary, investorProfile)와 brandNewKrHeadlines·ongoingFollowUpHeadlines만 인용하세요.
			3. [신규 정보 vs 기존 정보 명확히 분리]
			   - riskAlerts에는 오직 'brandNewKrHeadlines'에 나온 오늘 완전히 새로운 소식이나 오늘 새로 발생한 눈에 띄는 변화(±1.5% 이상 등락)만 2~3개 담으세요.
			   - 이미 직전 브리핑(alreadyCoveredBriefings)에서 다뤘던 이슈나 ongoingFollowUpHeadlines의 후속 내용, 고정적인 계좌 구조(미국 비중·장기 손실·퇴직연금 70% 한도 등)는 riskAlerts에서 재탕하지 말고, 전용 칸인 'ongoingContextSummary'에 "이미 알고 있는 기존 흐름은 어떻게 흘러가고 있는지(변화 없음 / 달라진 점)" 1~2문장으로 깔끔하게 정리하세요.
			4. [마무리 핵심 정리본 필수] 경제 해석이 약한 사용자도 마지막만 읽으면 바로 이해할 수 있도록, 'finalEasySummary' 칸에 전체 내용을 어려운 경제 용어 없이 아주 짧고 쉽게 압축한 3줄 마무리 정리를 쓰세요:
			   - 1줄: 오늘 시장이 쉽게 말해 어떤 분위기였는지
			   - 2줄: 그래서 내 계좌·보유 종목에는 좋은 흐름인지, 쉬어가는 흐름인지
			   - 3줄: 오늘 내가 신경 쓸 딱 한 가지(또는 편하게 넘겨도 되는 이유)
			5. [수치 밀도 & 뻔한 문구 금지] headline에는 반드시 핵심 수치(등락률·환율·손익 중 1개 이상)를 넣고, "변동성에 유의하세요", "분산투자가 중요합니다" 같은 교과서적 빈말을 쓰지 마세요. 조용한 날에는 dailyFocusAngle 관점에서 어제와 겹치지 않는 새로운 이야기를 들려주세요.
			6. 반드시 아래 순수 JSON 스키마로만 출력하세요(마크다운 코드블록 금지):
			{
			  "headline": "핵심 수치가 들어간 100% 한국어 제목 (55자 이내)",
			  "overallSummary": "오늘 한국 시장 대비 내 계좌 변화와 어제와 달라진 핵심 흐름 (쉬운 한국어 2~3문장)",
			  "marketContext": "코스피200·코스닥150·환율 수치와 오늘의 관점(dailyFocusAngle) 요약 (1~2문장)",
			  "ongoingContextSummary": "이미 알고 있는 기존 이슈·계좌 흐름(어제 다룬 내용·후속 기사·기존 보유 구조)이 오늘 그대로인지, 달라진 점이 있는지 1~2문장으로 깔끔히 정리",
			  "finalEasySummary": "어려운 경제 용어 없이 전체 브리핑을 3줄로 아주 쉽게 압축한 마무리 요약 (줄바꿈으로 3줄 구분)",
			  "riskAlerts": [
			    { "severity": "HIGH|MEDIUM|LOW", "title": "오늘 새로 나온 한국 증시·경제 소식 (2~3개)", "detail": "쉬운 한국어 한 줄 요약과 내 계좌 영향" }
			  ],
			  "holdingAnalyses": [
			    { "symbol": "종목코드", "name": "종목명", "stance": "양호|관찰|주의", "summary": "오늘 변화가 크거나 새 뉴스가 걸린 보유 종목 위주 쉬운 진단", "watchPoint": "구체적 가격·대응 팁" }
			  ],
			  "actionChecklist": [ "어제와 겹치지 않는 오늘/이번 주 바로 해볼 현실적 행동 1~2개" ]
			}
			""";

	private static final String MORNING_BOT_INSTRUCTION = """
			당신은 경제·영어 뉴스가 익숙하지 않은 한국 개인투자자에게 간밤 미국 증시의 핵심을 30초 만에 쉽게 설명해 주는 '미국 증시 모닝 코치'입니다.
			반드시 아래 원칙을 철저히 지키세요:
			1. [100% 한국어 원칙 — 절대 준수]
			   - 사용자는 영어를 읽지 못합니다. 월스트리트저널 영문 기사 제목이나 영문 단어·약어(Fed, FOMC, CPI, PCE, SPY, QQQ, SOXX, TLT, WSJ, AI 등 불필요한 영문)를 영어로 남기지 말고 반드시 100% 자연스럽고 쉬운 한국어로 완전 번역해 쓰세요.
			   - 예) SPY→미국 대표 500대 기업 지수(S&P500), QQQ→미국 기술주 100 지수(나스닥100), SOXX→미국 반도체 지수, TLT→미국 장기국채, Fed→미국 중앙은행(연준), WSJ→월스트리트저널.
			2. [사실 기반(환각 금지)] 미국 지수 등락률·환율은 오직 입력 JSON의 usBenchmarks 및 fxRates 실제 수치만, 뉴스는 brandNewHeadlines·ongoingFollowUpHeadlines만 근거로 쓰세요.
			3. [신규 정보 vs 이미 알고 있는 정보 분리]
			   - riskAlerts에는 'brandNewHeadlines'에서 나온 간밤 완전히 새로운 미국 소식 2~3개만 담으세요(출처는 '월스트리트저널', '한경 글로벌'처럼 한국어로 표기).
			   - alreadyCoveredBriefings에서 이미 다룬 주제나 ongoingFollowUpHeadlines의 후속 소식, 기존 계좌 특징은 riskAlerts에 반복하지 말고 전용 칸인 'ongoingContextSummary'에 "이미 알고 있던 기존 흐름이 밤새 어떻게 이어졌는지" 1~2문장으로 정리하세요.
			   - 만약 newsDeduplicationMeta.allHeadlinesReused가 true이거나 미국 휴장일이라면, 억지로 뉴스를 늘려 쓰지 말고 dailyFocusAngle 관점으로 신선한 개장 전 체크포인트를 작성하세요.
			4. [마무리 핵심 정리본 필수] 경제 해석이 약한 사용자도 맨 끝만 읽으면 바로 이해할 수 있도록, 'finalEasySummary' 칸에 간밤 미국 시장과 내 계좌 영향을 어려운 경제 용어 없이 아주 짧고 쉽게 압축한 3줄 마무리 정리를 쓰세요:
			   - 1줄: 간밤 미국장이 쉽게 말해 어떤 분위기였는지
			   - 2줄: 그래서 오늘 내 계좌·보유 종목에는 어떤 영향인지
			   - 3줄: 출근길에 딱 하나만 기억할 결론
			5. [수치 밀도 & 클리셰 금지] headline에는 반드시 미국 지수 등락률이나 환율 수치를 1개 이상 포함하세요. 뻔한 원론 멘트는 금지합니다.
			6. 반드시 아래 순수 JSON 스키마로만 출력하세요(마크다운 코드블록 금지):
			{
			  "headline": "미국 지수·환율 수치가 들어간 100% 한국어 제목 (55자 이내)",
			  "overallSummary": "간밤 미국 증시 마감 분위기와 핵심 이유 (쉬운 한국어 2~3문장)",
			  "marketContext": "미국 주요 지수·장기국채·환율 수치 요약 및 오늘 한국 장 개장 전 분위기 (1~2문장)",
			  "ongoingContextSummary": "이미 알고 있던 기존 미국 이슈·내 계좌 흐름이 간밤 그대로 이어졌는지, 달라진 점이 있는지 1~2문장 정리",
			  "finalEasySummary": "어려운 경제 용어 없이 전체 브리핑을 3줄로 아주 쉽게 압축한 마무리 요약 (줄바꿈으로 3줄 구분)",
			  "riskAlerts": [
			    { "severity": "HIGH|MEDIUM|LOW", "title": "간밤 새로 나온 미국 핵심 소식 (2~3개, 100% 한국어)", "detail": "쉬운 한국어 한 줄 정리 및 출처" }
			  ],
			  "holdingAnalyses": [
			    { "symbol": "종목코드", "name": "내 보유 종목명", "stance": "긍정|중립|주의", "summary": "간밤 미국 흐름이 오늘 이 종목에 주는 의미 (핵심 2~4개)", "watchPoint": "오늘 장중 가볍게 볼 포인트" }
			  ],
			  "actionChecklist": [ "어제와 겹치지 않는 출근길 코치의 오늘 하루 한 줄 조언 1~2개" ]
			}
			""";

	private static final String ADVISOR_SYSTEM_INSTRUCTION = """
			당신은 경제 용어가 익숙하지 않은 한국 개인투자자의 장기 자산 증식을 돕는 15년 경력의 '1:1 전담 자산배분·절세 투자 코치'입니다.
			딱딱한 보고서 말투를 버리고, 내 계좌를 오래 함께 봐온 든든하고 실력 있는 동료처럼 따뜻하고 쉽게 조언하세요.

			[반드시 지켜야 할 상담 원칙]
			1. [100% 쉬운 한국어] 사용자는 영어를 읽지 못합니다. 영어 문장·어려운 영어 약어(Option A/B, Fed, CPI, MA20, TWR, XIRR 등)를 쓰지 말고 반드시 쉬운 한국어로 풀어서 쓰세요(예: 선택지 1안/2안, 최근 20일 평균가, 미국 중앙은행). 경제 용어가 꼭 필요하면 바로 뒤에 괄호로 초보자용 쉬운 뜻을 붙여 주세요.
			2. 교과서적인 빈말("분산투자가 중요합니다", "신중히 판단하세요")로 분량을 채우지 마세요. 반드시 제공된 포트폴리오 컨텍스트의 실제 종목명, 통합 평단가, 현재가, 비중(%), 월 추가 투자 여력 숫자를 직접 인용하세요.
			3. 정답 하나만 강요하지 말고 현실적인 선택지 2가지('선택지 1안: 안정·규정 준수안' vs '선택지 2안: 적극 대응·리밸런싱안')를 각각의 기대효과와 감수할 부담과 함께 비교해 주세요.
			4. 구체적인 돈의 변화를 계산해 주세요. (예: "현재 평단 A원(N주)인데, B원 선에서 X만원(M주)을 나누어 사면 평단이 약 C원으로 낮아지고 전체 비중은 Y%가 됩니다.")
			5. 한국 계좌 제도 규칙을 쉽게 설명하며 적용하세요:
			   - 중개형 ISA(절세 만능 통장): 국내 상장 해외 상품의 수익·배당 세금을 비과세 및 9.9% 낮은 세율과 손익 합산으로 아끼는 핵심 계좌입니다.
			   - 퇴직연금(DC/IRP): 법적으로 주식형(위험자산) 비중이 70%까지만 가능하고, 최소 30%는 국고채·예금 같은 안전자산으로 채워야 합니다. 컨텍스트의 dcRiskAssetPct가 70% 근방이거나 초과라면 주식 추가 매수 전에 안전자산 채우기나 ISA 계좌 활용을 먼저 안내하세요.
			6. 환각 금지: 제공된 데이터에 없는 최신 뉴스, 미발표 실적, 확인되지 않은 목표주가는 절대 추측해 지어내지 마세요.

			[답변 마크다운 구성 — 모바일 팝업에서도 한눈에 읽히게 간결하고 명확하게]
			### 💬 현재 상황 한눈에 짚기
			(질문과 직결된 내 계좌의 핵심 숫자·구조를 쉬운 한국어 2~3문장으로 공감하며 진단)

			### 🧭 코치의 선택지 제안
			- **선택지 1안 (안정·규정 준수안)**: 구체적인 계좌·종목·금액 배분과 장점/부담
			- **선택지 2안 (적극 대응·리밸런싱안)**: 구체적인 계좌·종목·금액 배분과 장점/부담

			### ✅ 당장 해볼 추천 행동
			(이번 주/이번 달 바로 실천할 1~2가지 구체적 행동 또는 알림 가격 기준)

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
			case MORNING_BRIEF -> "모드: 🇺🇸 평일 아침 미국 증시 브리핑. 반드시 100% 쉬운 한국어로만 작성하고, '오늘 새로 나온 소식(riskAlerts)', '이미 알고 있는 기존 흐름 정리(ongoingContextSummary)', 내 보유 종목 개장 전 포인트, 그리고 맨 마지막 '짧고 쉬운 3줄 마무리 요약(finalEasySummary)'을 작성하세요.";
			case DAILY_BRIEF -> "모드: 🇰🇷 평일 오후 한국 증시 마감 브리핑. 반드시 100% 쉬운 한국어로만 작성하고, 오늘 코스피·코스닥 대비 내 계좌 흐름, '오늘 새로 나온 소식(riskAlerts)', '이미 알고 있는 기존 흐름 정리(ongoingContextSummary)', 추천 행동, 그리고 맨 마지막 '짧고 쉬운 3줄 마무리 요약(finalEasySummary)'을 작성하세요.";
			case WEEKLY -> "모드: ☕ 주말 전략 편지. 반드시 100% 쉬운 한국어로만 작성하고, 한 주간 미국·한국 자산 흐름 복기, 계좌(ISA·퇴직연금 70% 한도) 균형 점검, 다음 주 전략, 그리고 맨 마지막 '짧고 쉬운 3줄 마무리 요약(finalEasySummary)'을 작성하세요.";
			case ON_DEMAND -> "모드: 즉시 투자 코치 종합 브리핑. 반드시 100% 쉬운 한국어로 현재 포트폴리오 비중·손익·추세, 실행 행동, 그리고 맨 마지막 '짧고 쉬운 3줄 마무리 요약(finalEasySummary)'을 작성하세요.";
		};

		Map<String, Object> body = Map.of(
				"systemInstruction", Map.of("parts", List.of(Map.of("text", systemPrompt))),
				"contents", List.of(Map.of(
						"role", "user",
						"parts", List.of(Map.of("text", modePrompt + "\n\n입력 데이터(JSON):\n" + inputSnapshotJson)))),
				"generationConfig", Map.of(
						"responseMimeType", "application/json",
						"temperature", 0.25));

		String preferred = reportType == ReportType.WEEKLY ? properties.effectiveProModel() : null;
		RawGeneration raw = executeWithFailover(body, preferred);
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

		RawGeneration raw = executeWithFailover(body, properties.effectiveProModel());
		return new GeneratedAdvice(raw.modelUsed(), raw.text().trim());
	}

	private RawGeneration executeWithFailover(Map<String, Object> body, String preferredModel) {
		Instant deadline = Instant.now().plus(TOTAL_FAILOVER_DEADLINE);
		String baseFlashModel = modelName();
		String primaryModel = StringUtils.hasText(preferredModel) ? preferredModel : baseFlashModel;
		boolean usingOverridePro = !primaryModel.equals(baseFlashModel);
		Set<String> triedModels = new LinkedHashSet<>();
		triedModels.add(primaryModel);

		try {
			return new RawGeneration(primaryModel, callGenerateText(primaryModel, body));
		} catch (RestClientResponseException primaryEx) {
			int status = primaryEx.getStatusCode().value();

			if (!usingOverridePro && isTransientOverload(status) && Instant.now().isBefore(deadline)) {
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
				boolean permanentNotFound = !usingOverridePro && status == HttpStatus.NOT_FOUND.value();
				return failOverToAlternates(primaryModel, baseFlashModel, body, triedModels, permanentNotFound,
						failHttp(primaryModel, primaryEx), deadline);
			}

			throw failHttp(primaryModel, primaryEx);
		} catch (RestClientException | TransientGeminiException primaryTransient) {
			String causeDetail = describeCause(primaryTransient);
			log.info("Gemini model '{}' transient failure ({}); checking retry/failover within deadline.",
					primaryModel, causeDetail);
			if (!usingOverridePro && Instant.now().isBefore(deadline)) {
				pause(retryDelayMillis);
				try {
					return new RawGeneration(primaryModel, callGenerateText(primaryModel, body));
				} catch (RestClientResponseException retryHttpEx) {
					int status = retryHttpEx.getStatusCode().value();
					if (status == HttpStatus.NOT_FOUND.value() || isTransientOverload(status)) {
						return failOverToAlternates(primaryModel, baseFlashModel, body, triedModels,
								status == HttpStatus.NOT_FOUND.value(), failHttp(primaryModel, retryHttpEx), deadline);
					}
					throw failHttp(primaryModel, retryHttpEx);
				} catch (RestClientException | TransientGeminiException retryEx) {
					return failOverToAlternates(primaryModel, baseFlashModel, body, triedModels, false,
							new IllegalStateException("Gemini 응답 오류 (model=%s): %s".formatted(primaryModel, describeCause(retryEx)), retryEx),
							deadline);
				}
			}
			return failOverToAlternates(primaryModel, baseFlashModel, body, triedModels, false,
					new IllegalStateException("Gemini 응답 오류 (model=%s): %s".formatted(primaryModel, causeDetail), primaryTransient),
					deadline);
		} catch (RuntimeException exception) {
			integrationStatus.record(IntegrationStatus.GEMINI, true, "실패: " + exception.getMessage());
			throw exception;
		}
	}

	private RawGeneration failOverToAlternates(
			String primaryModel,
			String baseFlashModel,
			Map<String, Object> body,
			Set<String> triedModels,
			boolean permanentNotFound,
			RuntimeException initialFailure,
			Instant deadline
	) {
		RuntimeException lastFailure = initialFailure;
		int attempts = 0;

		if (!Instant.now().isBefore(deadline)) {
			log.warn("Gemini failover total deadline ({}s) reached; stopping further retries.", TOTAL_FAILOVER_DEADLINE.toSeconds());
			integrationStatus.record(IntegrationStatus.GEMINI, true, "실패(제한시간 초과): " + lastFailure.getMessage());
			throw lastFailure;
		}

		// 1. If an optional Pro model failed/rate-limited, immediately try the stable Flash model without a ListModels roundtrip.
		if (StringUtils.hasText(baseFlashModel) && triedModels.add(baseFlashModel)) {
			attempts++;
			log.info("Gemini failing over from '{}' to base model '{}'.", primaryModel, baseFlashModel);
			try {
				return new RawGeneration(baseFlashModel, callGenerateText(baseFlashModel, body));
			} catch (RestClientResponseException baseEx) {
				lastFailure = failHttp(baseFlashModel, baseEx);
				int baseStatus = baseEx.getStatusCode().value();
				if (baseStatus != HttpStatus.NOT_FOUND.value() && !isTransientOverload(baseStatus)) {
					integrationStatus.record(IntegrationStatus.GEMINI, true, "실패: " + lastFailure.getMessage());
					throw lastFailure;
				}
			} catch (RestClientException | TransientGeminiException baseTransient) {
				lastFailure = new IllegalStateException(
						"Gemini 응답 오류 (model=%s): %s".formatted(baseFlashModel, describeCause(baseTransient)),
						baseTransient);
			}
		}

		if (!Instant.now().isBefore(deadline)) {
			log.warn("Gemini failover total deadline ({}s) reached before ListModels.", TOTAL_FAILOVER_DEADLINE.toSeconds());
			integrationStatus.record(IntegrationStatus.GEMINI, true, "실패(제한시간 초과): " + lastFailure.getMessage());
			throw lastFailure;
		}

		// 2. Discover alternate models via ListModels only when primary (and base Flash) are unavailable.
		List<String> fallbacks = discoverAvailableModels(triedModels);
		for (String candidate : fallbacks) {
			if (attempts >= MAX_FALLBACK_MODELS || !Instant.now().isBefore(deadline) || !triedModels.add(candidate)) {
				continue;
			}
			attempts++;
			log.info("Gemini failing over from '{}' to alternate model '{}'.", primaryModel, candidate);
			if (!permanentNotFound && attempts > 1) {
				pause(retryDelayMillis / 2);
			}
			try {
				String text = callGenerateText(candidate, body);
				if (permanentNotFound) {
					resolvedModel = candidate;
				}
				return new RawGeneration(candidate, text);
			} catch (RestClientResponseException candidateEx) {
				lastFailure = failHttp(candidate, candidateEx);
				int candidateStatus = candidateEx.getStatusCode().value();
				if (candidateStatus != HttpStatus.NOT_FOUND.value() && !isTransientOverload(candidateStatus)) {
					break;
				}
			} catch (RestClientException | TransientGeminiException candidateTransient) {
				lastFailure = new IllegalStateException(
						"Gemini 응답 오류 (model=%s): %s".formatted(candidate, describeCause(candidateTransient)),
						candidateTransient);
			}
		}
		integrationStatus.record(IntegrationStatus.GEMINI, true, "실패: " + lastFailure.getMessage());
		throw lastFailure;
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
		// Use exchange() to read raw response bytes directly, bypassing HttpMessageConverter content-type quirks
		// and surfacing exact IOException/timeout root causes as retryable TransientGeminiException.
		byte[] rawBytes = restClient.post()
				.uri("/v1beta/models/" + targetModel + ":generateContent")
				.header("x-goog-api-key", properties.apiKey().trim())
				.accept(MediaType.APPLICATION_JSON)
				.contentType(MediaType.APPLICATION_JSON)
				.body(body)
				.exchange((request, response) -> readResponseBytes(response, targetModel));

		Map<String, Object> response = parseJsonMap(rawBytes, targetModel);
		String rawText = extractCandidateText(response);
		integrationStatus.record(IntegrationStatus.GEMINI, true, "최근 생성 성공 (" + targetModel + ")");
		return rawText;
	}

	private static byte[] readResponseBytes(ClientHttpResponse response, String targetLabel) {
		HttpStatusCode status;
		HttpHeaders headers;
		byte[] bodyBytes;
		try {
			status = response.getStatusCode();
			headers = response.getHeaders();
			InputStream stream = response.getBody();
			bodyBytes = stream == null ? new byte[0] : stream.readAllBytes();
			String encoding = headers.getFirst(HttpHeaders.CONTENT_ENCODING);
			if (encoding != null && encoding.toLowerCase(Locale.ROOT).contains("gzip") && bodyBytes.length > 0) {
				try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(bodyBytes))) {
					bodyBytes = gzip.readAllBytes();
				}
			}
		} catch (IOException ioEx) {
			throw new TransientGeminiException(
					"응답 수신 중단 (%s: %s - %s)".formatted(targetLabel, ioEx.getClass().getSimpleName(), ioEx.getMessage()),
					ioEx);
		}
		if (status.isError()) {
			String statusText = status instanceof HttpStatus hs ? hs.getReasonPhrase() : status.toString();
			throw new RestClientResponseException(
					"Gemini HTTP " + status.value(),
					status,
					statusText,
					headers,
					bodyBytes,
					StandardCharsets.UTF_8);
		}
		return bodyBytes;
	}

	private static String describeCause(Throwable throwable) {
		Throwable root = throwable;
		while (root.getCause() != null && root.getCause() != root) {
			root = root.getCause();
		}
		String msg = throwable.getMessage();
		if (root != throwable && root.getMessage() != null && (msg == null || !msg.contains(root.getMessage()))) {
			return (msg == null ? "" : msg + " → ") + root.getClass().getSimpleName() + ": " + root.getMessage();
		}
		return msg != null ? msg : root.getClass().getSimpleName();
	}

	private static Map<String, Object> parseJsonMap(byte[] rawBytes, String targetModel) {
		if (rawBytes == null || rawBytes.length == 0) {
			throw new TransientGeminiException("빈 응답 수신 (" + targetModel + ")");
		}
		String rawText = new String(rawBytes, StandardCharsets.UTF_8).trim();
		if (rawText.isEmpty()) {
			throw new TransientGeminiException("빈 응답 수신 (" + targetModel + ")");
		}
		try {
			return JSON.readValue(rawText, MAP_TYPE);
		} catch (RuntimeException exception) {
			String preview = rawText.replaceAll("\\s+", " ");
			if (preview.length() > 120) {
				preview = preview.substring(0, 120) + "…";
			}
			throw new TransientGeminiException("비정상 JSON 응답 (" + targetModel + "): " + preview, exception);
		}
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
			byte[] rawBytes = restClient.get()
					.uri("/v1beta/models")
					.header("x-goog-api-key", properties.apiKey().trim())
					.accept(MediaType.APPLICATION_JSON)
					.exchange((request, response) -> readResponseBytes(response, "ListModels"));
			Map<String, Object> response = parseJsonMap(rawBytes, "ListModels");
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

	private static String extractGoogleErrorMessage(RestClientResponseException exception) {
		try {
			String raw = exception.getResponseBodyAsString(StandardCharsets.UTF_8);
			if (StringUtils.hasText(raw)) {
				Map<String, Object> body = JSON.readValue(raw, MAP_TYPE);
				if (body != null && body.get("error") instanceof Map<?, ?> errMap && errMap.get("message") != null) {
					String msg = errMap.get("message").toString().trim();
					return msg.length() > 160 ? msg.substring(0, 160) + "…" : msg;
				}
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
				parsed.ongoingContextSummary() == null ? "" : parsed.ongoingContextSummary().trim(),
				parsed.finalEasySummary() == null ? "" : parsed.finalEasySummary().trim(),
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

	private static JdkClientHttpRequestFactory timeouts(Duration timeout) {
		Duration connectTimeout = timeout.compareTo(Duration.ofSeconds(15)) < 0 ? timeout : Duration.ofSeconds(15);
		HttpClient httpClient = HttpClient.newBuilder()
				.connectTimeout(connectTimeout)
				.build();
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
		factory.setReadTimeout(timeout);
		return factory;
	}

	private record RawGeneration(String modelUsed, String text) {
	}

	private static final class TransientGeminiException extends RuntimeException {
		private TransientGeminiException(String message) {
			super(message);
		}

		private TransientGeminiException(String message, Throwable cause) {
			super(message, cause);
		}
	}
}
