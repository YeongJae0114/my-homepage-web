package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender.DiscordEmbedMessage;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender.EmbedField;
import com.myhome.backend.domain.portfolio.client.GeminiReportClient;
import com.myhome.backend.domain.portfolio.client.GeminiReportClient.GeneratedReport;
import com.myhome.backend.domain.portfolio.client.IntegrationStatus;
import com.myhome.backend.domain.portfolio.client.TossInvestClient;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.AiReportDetailResponse;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.AiReportSummaryResponse;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.HoldingAnalysis;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.RiskAlert;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.StructuredReportContent;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.DashboardResponse;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.Holding;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.InstrumentInsightResponse;
import com.myhome.backend.domain.portfolio.entity.AiReport;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportDataSource;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportStatus;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportType;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.EventType;
import com.myhome.backend.domain.portfolio.repository.AiReportRepository;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

@Slf4j
@Service
public class AiReportServiceImpl implements AiReportService {

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final AiReportRepository reportRepository;
	private final DashboardService dashboardService;
	private final InstrumentInsightService insightService;
	private final GeminiReportClient geminiClient;
	private final TossInvestClient tossClient;
	private final DiscordNotificationSender discordSender;
	private final IntegrationStatus integrationStatus;
	private final TransactionTemplate txTemplate;
	private final Clock clock;
	private final boolean asyncExecution;
	private final AtomicBoolean generating = new AtomicBoolean(false);
	private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
		Thread thread = new Thread(runnable, "portfolio-ai-report");
		thread.setDaemon(true);
		return thread;
	});

	@Autowired
	public AiReportServiceImpl(
			AiReportRepository reportRepository,
			DashboardService dashboardService,
			InstrumentInsightService insightService,
			GeminiReportClient geminiClient,
			TossInvestClient tossClient,
			DiscordNotificationSender discordSender,
			IntegrationStatus integrationStatus,
			PlatformTransactionManager transactionManager
	) {
		this(reportRepository, dashboardService, insightService, geminiClient, tossClient, discordSender,
				integrationStatus, new TransactionTemplate(transactionManager), Clock.systemUTC(), true);
	}

	AiReportServiceImpl(
			AiReportRepository reportRepository,
			DashboardService dashboardService,
			InstrumentInsightService insightService,
			GeminiReportClient geminiClient,
			TossInvestClient tossClient,
			DiscordNotificationSender discordSender,
			IntegrationStatus integrationStatus,
			TransactionTemplate txTemplate,
			Clock clock,
			boolean asyncExecution
	) {
		this.reportRepository = reportRepository;
		this.dashboardService = dashboardService;
		this.insightService = insightService;
		this.geminiClient = geminiClient;
		this.tossClient = tossClient;
		this.discordSender = discordSender;
		this.integrationStatus = integrationStatus;
		this.txTemplate = txTemplate;
		this.clock = clock;
		this.asyncExecution = asyncExecution;
	}

	@PreDestroy
	void shutdown() {
		executor.shutdownNow();
	}

	@Override
	public List<AiReportSummaryResponse> getReports() {
		return txTemplate.execute(status -> reportRepository.findTop20ByOrderByCreatedAtDesc().stream()
				.map(AiReportSummaryResponse::from)
				.toList());
	}

	@Override
	public AiReportDetailResponse getReport(Long id) {
		AiReport report = txTemplate.execute(status -> reportRepository.findById(id)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "리포트를 찾을 수 없습니다")));
		return toDetail(report);
	}

	@Override
	public void deleteReport(Long id) {
		txTemplate.executeWithoutResult(status -> {
			if (!reportRepository.existsById(id)) {
				throw new ResponseStatusException(HttpStatus.NOT_FOUND, "리포트를 찾을 수 없습니다");
			}
			reportRepository.deleteById(id);
		});
	}

	@Override
	public AiReportDetailResponse startReportGeneration(ReportType reportType, boolean notifyDiscord) {
		ReportType effectiveType = reportType == null ? ReportType.ON_DEMAND : reportType;
		if (!geminiClient.isConfigured()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "GEMINI_API_KEY가 설정되지 않았습니다");
		}
		if (!generating.compareAndSet(false, true)) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "AI 리포트 생성이 이미 진행 중입니다. 잠시 후 확인하세요.");
		}

		AiReport created;
		try {
			Instant now = clock.instant();
			LocalDate today = LocalDate.ofInstant(now, SEOUL);
			ReportDataSource initialSource = tossClient.isConfigured() ? ReportDataSource.TOSS_AND_KIS : ReportDataSource.KIS_ONLY;
			created = txTemplate.execute(status -> reportRepository.save(AiReport.builder()
					.reportDate(today)
					.reportType(effectiveType)
					.status(ReportStatus.GENERATING)
					.modelName(geminiClient.modelName())
					.marketDataSource(initialSource)
					.createdAt(now)
					.build()));
		} catch (RuntimeException exception) {
			generating.set(false);
			throw exception;
		}

		Long reportId = created.getId();
		Runnable job = () -> {
			try {
				completeReport(reportId, effectiveType, notifyDiscord);
			} finally {
				generating.set(false);
			}
		};

		if (asyncExecution) {
			executor.submit(job);
			return toDetail(created);
		} else {
			job.run();
			return getReport(reportId);
		}
	}

	@Override
	public void generateScheduledDailyBrief() {
		if (!geminiClient.isConfigured()) {
			integrationStatus.record(IntegrationStatus.GEMINI, false, "키 미설정: 브리핑 건너뜀");
			return;
		}
		LocalDate today = LocalDate.ofInstant(clock.instant(), SEOUL);
		if (tossClient.isConfigured() && tossClient.isKrMarketHoliday(today)) {
			log.info("Skipping daily brief on KR market holiday ({}).", today);
			return;
		}
		runScheduled(ReportType.DAILY_BRIEF);
	}

	@Override
	public void generateScheduledWeeklyReport() {
		if (!geminiClient.isConfigured()) {
			integrationStatus.record(IntegrationStatus.GEMINI, false, "키 미설정: 주간 리포트 건너뜀");
			return;
		}
		runScheduled(ReportType.WEEKLY);
	}

	private void runScheduled(ReportType type) {
		DashboardResponse dashboard = dashboardService.getDashboard("3M");
		if (dashboard.accounts().isEmpty() && dashboard.holdings().isEmpty()) {
			log.info("Skipping scheduled {} report: portfolio has no accounts or holdings.", type);
			return;
		}
		if (!generating.compareAndSet(false, true)) {
			log.info("Skipping scheduled {} report: generation already in progress.", type);
			return;
		}
		try {
			Instant now = clock.instant();
			LocalDate today = LocalDate.ofInstant(now, SEOUL);
			AiReport created = txTemplate.execute(status -> reportRepository.save(AiReport.builder()
					.reportDate(today)
					.reportType(type)
					.status(ReportStatus.GENERATING)
					.modelName(geminiClient.modelName())
					.marketDataSource(tossClient.isConfigured() ? ReportDataSource.TOSS_AND_KIS : ReportDataSource.KIS_ONLY)
					.createdAt(now)
					.build()));
			completeReport(created.getId(), type, true);
		} finally {
			generating.set(false);
		}
	}

	private void completeReport(Long reportId, ReportType reportType, boolean notifyDiscord) {
		try {
			SnapshotPayload snapshot = buildAnonymizedSnapshot();
			String inputJson = JSON.writeValueAsString(snapshot.payload());
			GeneratedReport generated = geminiClient.generateReportWithMeta(reportType, inputJson);
			StructuredReportContent content = generated.content();
			String contentJson = JSON.writeValueAsString(content);
			Instant completedAt = clock.instant();

			txTemplate.executeWithoutResult(status -> reportRepository.findById(reportId).ifPresent(entity ->
					entity.complete(generated.modelUsed(), snapshot.dataSource(), content.headline(), contentJson, inputJson, completedAt)));

			if (notifyDiscord && discordSender.isConfigured()) {
				sendReportToDiscord(reportId, reportType, snapshot.reportDate(), content);
			}
		} catch (RuntimeException exception) {
			log.warn("AI report #{} generation failed: {}", reportId, exception.getMessage());
			Instant completedAt = clock.instant();
			txTemplate.executeWithoutResult(status -> reportRepository.findById(reportId).ifPresent(entity ->
					entity.fail(exception.getMessage(), completedAt)));
		}
	}

	/** Anonymizes portfolio data: excludes account names, institution names, and account numbers. */
	private SnapshotPayload buildAnonymizedSnapshot() {
		DashboardResponse dashboard = dashboardService.getDashboard("3M");
		LocalDate today = LocalDate.ofInstant(clock.instant(), SEOUL);

		Set<Long> uniqueInstrumentIds = new LinkedHashSet<>();
		for (Holding holding : dashboard.holdings()) {
			uniqueInstrumentIds.add(holding.instrumentId());
		}

		boolean anyToss = false;
		Map<Long, InstrumentInsightResponse> insights = new LinkedHashMap<>();
		for (Long instrumentId : uniqueInstrumentIds) {
			try {
				InstrumentInsightResponse insight = insightService.getInsight(instrumentId);
				insights.put(instrumentId, insight);
				if ("TOSS".equals(insight.source())) {
					anyToss = true;
				}
			} catch (RuntimeException exception) {
				log.debug("Skipping insight for instrument #{}: {}", instrumentId, exception.getMessage());
			}
		}

		List<Map<String, Object>> anonymizedAccounts = dashboard.accounts().stream()
				.map(acc -> Map.<String, Object>of(
						"accountType", acc.accountType().name(),
						"assetGroup", acc.group().name(),
						"valueKrw", acc.valueKrw()))
				.toList();

		List<Map<String, Object>> holdings = new ArrayList<>();
		for (Holding h : dashboard.holdings()) {
			Map<String, Object> item = new LinkedHashMap<>();
			item.put("symbol", h.symbol());
			item.put("name", h.name());
			item.put("market", h.market().name());
			item.put("tradingCurrency", h.tradingCurrency());
			item.put("quantity", h.quantity());
			item.put("avgPriceLocal", h.avgPriceLocal());
			item.put("currentPriceLocal", h.closePrice());
			item.put("priceDate", h.priceDate());
			item.put("marketValueKrw", h.marketValueKrw());
			item.put("unrealizedProfitKrw", h.unrealizedProfit());
			item.put("returnRatePct", h.returnRate());
			item.put("weightPct", h.weightPercent());
			if (h.priceEffect() != null) {
				item.put("priceEffectKrw", h.priceEffect());
				item.put("fxEffectKrw", h.fxEffect());
			}

			InstrumentInsightResponse insight = insights.get(h.instrumentId());
			if (insight != null) {
				item.put("insightSource", insight.source());
				if (insight.metrics() != null) {
					item.put("candleMetrics", insight.metrics());
				}
				if (insight.warnings() != null && !insight.warnings().isEmpty()) {
					item.put("warnings", insight.warnings());
				}
				if (insight.investorFlow() != null) {
					item.put("investorFlow", insight.investorFlow());
				}
			}
			holdings.add(item);
		}

		Map<String, Object> root = new LinkedHashMap<>();
		root.put("asOfDate", today.toString());
		root.put("summary", dashboard.summary());
		root.put("performance", dashboard.performance());
		root.put("allocation", dashboard.allocation());
		root.put("exposure", dashboard.exposure());
		root.put("fxRates", dashboard.freshness().fxRates());
		root.put("accountsByType", anonymizedAccounts);
		root.put("holdings", holdings);

		return new SnapshotPayload(today, anyToss ? ReportDataSource.TOSS_AND_KIS : ReportDataSource.KIS_ONLY, root);
	}

	private void sendReportToDiscord(Long reportId, ReportType type, LocalDate date, StructuredReportContent content) {
		EventType eventType = switch (type) {
			case DAILY_BRIEF -> EventType.DAILY_BRIEF;
			case WEEKLY -> EventType.WEEKLY_REPORT;
			case ON_DEMAND -> EventType.ON_DEMAND_REPORT;
		};
		String prefix = switch (type) {
			case DAILY_BRIEF -> "📊 [장 마감 AI 브리핑] ";
			case WEEKLY -> "📑 [주간 AI 포트폴리오 리포트] ";
			case ON_DEMAND -> "🤖 [AI 포트폴리오 리포트] ";
		};

		List<EmbedField> fields = new ArrayList<>();
		if (StringUtils.hasText(content.marketContext())) {
			fields.add(new EmbedField("시장 맥락", content.marketContext(), false));
		}
		if (!content.riskAlerts().isEmpty()) {
			StringBuilder risks = new StringBuilder();
			for (RiskAlert alert : content.riskAlerts()) {
				risks.append("• [").append(alert.severity()).append("] **")
						.append(alert.title()).append("**: ").append(alert.detail()).append("\n");
			}
			fields.add(new EmbedField("⚠️ 주요 리스크 점검", risks.toString().trim(), false));
		}
		if (!content.holdingAnalyses().isEmpty()) {
			StringBuilder holdingsText = new StringBuilder();
			for (HoldingAnalysis h : content.holdingAnalyses()) {
				holdingsText.append("• **").append(h.name()).append("** (`").append(h.stance()).append("`): ")
						.append(h.summary()).append("\n");
			}
			fields.add(new EmbedField("📌 보유 종목 진단", holdingsText.toString().trim(), false));
		}
		if (!content.actionChecklist().isEmpty()) {
			StringBuilder actions = new StringBuilder();
			for (String item : content.actionChecklist()) {
				actions.append("• ").append(item).append("\n");
			}
			fields.add(new EmbedField("✅ 점검 체크리스트", actions.toString().trim(), false));
		}

		discordSender.send(new DiscordEmbedMessage(
				eventType,
				null,
				reportId,
				prefix + date + " · " + content.headline(),
				content.overallSummary(),
				DiscordNotificationSender.COLOR_REPORT_EMERALD,
				fields), type == ReportType.ON_DEMAND);
	}

	private AiReportDetailResponse toDetail(AiReport report) {
		StructuredReportContent parsed = null;
		if (StringUtils.hasText(report.getContentJson())) {
			try {
				parsed = JSON.readValue(report.getContentJson(), StructuredReportContent.class);
			} catch (RuntimeException exception) {
				log.warn("Failed to parse stored AI report #{}: {}", report.getId(), exception.getMessage());
			}
		}
		return AiReportDetailResponse.from(report, parsed);
	}

	private record SnapshotPayload(LocalDate reportDate, ReportDataSource dataSource, Map<String, Object> payload) {
	}
}
