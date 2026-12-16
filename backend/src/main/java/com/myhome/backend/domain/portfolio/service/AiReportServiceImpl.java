package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender.DiscordEmbedMessage;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender.EmbedField;
import com.myhome.backend.domain.portfolio.client.GeminiReportClient;
import com.myhome.backend.domain.portfolio.client.GeminiReportClient.GeneratedReport;
import com.myhome.backend.domain.portfolio.client.IntegrationStatus;
import com.myhome.backend.domain.portfolio.client.KisClient;
import com.myhome.backend.domain.portfolio.client.KisClient.KisQuote;
import com.myhome.backend.domain.portfolio.client.MarketNewsRssClient;
import com.myhome.backend.domain.portfolio.client.MarketNewsRssClient.NewsHeadline;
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
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.entity.InvestorProfile;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.EventType;
import com.myhome.backend.domain.portfolio.repository.AiReportRepository;
import com.myhome.backend.domain.portfolio.repository.InvestorProfileRepository;
import jakarta.annotation.PreDestroy;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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
	private static final List<UsBenchmarkSpec> US_BENCHMARKS = List.of(
			new UsBenchmarkSpec("SPY", "S&P500 (SPY)", Market.AMEX),
			new UsBenchmarkSpec("QQQ", "나스닥100 (QQQ)", Market.NASDAQ),
			new UsBenchmarkSpec("SOXX", "반도체 (SOXX)", Market.NASDAQ),
			new UsBenchmarkSpec("TLT", "미 장기국채 (TLT)", Market.NASDAQ));

	private final AiReportRepository reportRepository;
	private final InvestorProfileRepository profileRepository;
	private final DashboardService dashboardService;
	private final InstrumentInsightService insightService;
	private final GeminiReportClient geminiClient;
	private final KisClient kisClient;
	private final TossInvestClient tossClient;
	private final MarketNewsRssClient newsRssClient;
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
			InvestorProfileRepository profileRepository,
			DashboardService dashboardService,
			InstrumentInsightService insightService,
			GeminiReportClient geminiClient,
			KisClient kisClient,
			TossInvestClient tossClient,
			MarketNewsRssClient newsRssClient,
			DiscordNotificationSender discordSender,
			IntegrationStatus integrationStatus,
			PlatformTransactionManager transactionManager
	) {
		this(reportRepository, profileRepository, dashboardService, insightService, geminiClient,
				kisClient, tossClient, newsRssClient, discordSender,
				integrationStatus, new TransactionTemplate(transactionManager), Clock.systemUTC(), true);
	}

	AiReportServiceImpl(
			AiReportRepository reportRepository,
			InvestorProfileRepository profileRepository,
			DashboardService dashboardService,
			InstrumentInsightService insightService,
			GeminiReportClient geminiClient,
			KisClient kisClient,
			TossInvestClient tossClient,
			MarketNewsRssClient newsRssClient,
			DiscordNotificationSender discordSender,
			IntegrationStatus integrationStatus,
			TransactionTemplate txTemplate,
			Clock clock,
			boolean asyncExecution
	) {
		this.reportRepository = reportRepository;
		this.profileRepository = profileRepository;
		this.dashboardService = dashboardService;
		this.insightService = insightService;
		this.geminiClient = geminiClient;
		this.kisClient = kisClient;
		this.tossClient = tossClient;
		this.newsRssClient = newsRssClient;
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
			throw new ResponseStatusException(HttpStatus.CONFLICT, "브리핑 생성이 이미 진행 중입니다. 잠시 후 확인하세요.");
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
	public void generateScheduledMorningBrief() {
		if (!geminiClient.isConfigured()) {
			integrationStatus.record(IntegrationStatus.GEMINI, false, "키 미설정: 모닝 브리핑 건너뜀");
			return;
		}
		runScheduled(ReportType.MORNING_BRIEF, false);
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
		runScheduled(ReportType.DAILY_BRIEF, true);
	}

	@Override
	public void generateScheduledWeeklyReport() {
		if (!geminiClient.isConfigured()) {
			integrationStatus.record(IntegrationStatus.GEMINI, false, "키 미설정: 주간 브리핑 건너뜀");
			return;
		}
		runScheduled(ReportType.WEEKLY, true);
	}

	private void runScheduled(ReportType type, boolean requirePortfolio) {
		DashboardResponse dashboard = dashboardService.getDashboard("3M");
		if (requirePortfolio && dashboard.accounts().isEmpty() && dashboard.holdings().isEmpty()) {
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
			SnapshotPayload snapshot = reportType == ReportType.MORNING_BRIEF
					? buildMorningCommuteSnapshot()
					: buildAnonymizedPortfolioSnapshot();
			String inputJson = JSON.writeValueAsString(snapshot.payload());
			GeneratedReport generated = geminiClient.generateReportWithMeta(reportType, inputJson);
			StructuredReportContent content = generated.content();
			String contentJson = JSON.writeValueAsString(content);
			Instant completedAt = clock.instant();

			txTemplate.executeWithoutResult(status -> reportRepository.findById(reportId).ifPresent(entity ->
					entity.complete(generated.modelUsed(), snapshot.dataSource(), content.headline(), contentJson, inputJson, completedAt)));

			if (notifyDiscord && discordSender.isConfigured()) {
				sendCoachBriefingToDiscord(reportId, reportType, snapshot, content);
			}
		} catch (RuntimeException exception) {
			log.warn("AI report #{} generation failed: {}", reportId, exception.getMessage());
			Instant completedAt = clock.instant();
			txTemplate.executeWithoutResult(status -> reportRepository.findById(reportId).ifPresent(entity ->
					entity.fail(exception.getMessage(), completedAt)));
		}
	}

	private SnapshotPayload buildMorningCommuteSnapshot() {
		DashboardResponse dashboard = dashboardService.getDashboard("1M");
		LocalDate today = LocalDate.ofInstant(clock.instant(), SEOUL);

		List<Map<String, Object>> benchmarks = new ArrayList<>();
		List<String> benchmarkLines = new ArrayList<>();
		if (kisClient != null && kisClient.isConfigured()) {
			for (UsBenchmarkSpec spec : US_BENCHMARKS) {
				try {
					KisQuote q = kisClient.fetchOverseasQuote(spec.market(), spec.symbol());
					if (q != null && q.price() != null) {
						Map<String, Object> row = new LinkedHashMap<>();
						row.put("symbol", spec.symbol());
						row.put("label", spec.label());
						row.put("closeUsd", q.price());
						row.put("dailyChangePct", q.dailyChangePct());
						benchmarks.add(row);
						String pct = q.dailyChangePct() == null ? ""
								: " (%s%s%%)".formatted(q.dailyChangePct().signum() > 0 ? "+" : "", q.dailyChangePct().toPlainString());
						benchmarkLines.add("• %s: $%s%s".formatted(spec.label(), q.price().stripTrailingZeros().toPlainString(), pct));
					}
				} catch (RuntimeException exception) {
					log.debug("Skipping US benchmark {}: {}", spec.symbol(), exception.getMessage());
				}
			}
		}

		List<String> holdingNames = dashboard.holdings().stream().map(Holding::name).distinct().toList();
		List<NewsHeadline> headlines = newsRssClient == null ? List.of() : newsRssClient.fetchOvernightHeadlines(holdingNames);

		List<Map<String, Object>> myHoldings = new ArrayList<>();
		Set<Long> seen = new LinkedHashSet<>();
		for (Holding h : dashboard.holdings()) {
			if (!seen.add(h.instrumentId())) {
				continue;
			}
			Map<String, Object> item = new LinkedHashMap<>();
			item.put("symbol", h.symbol());
			item.put("name", h.name());
			item.put("exposureRegion", h.exposureRegion().name());
			item.put("returnRatePct", h.returnRate());
			item.put("weightPct", h.weightPercent());
			myHoldings.add(item);
		}

		Map<String, Object> root = new LinkedHashMap<>();
		root.put("asOfDate", today.toString());
		root.put("usBenchmarks", benchmarks);
		root.put("fxRates", dashboard.freshness().fxRates());
		root.put("overnightHeadlines", headlines.stream()
				.map(n -> Map.of("source", n.source(), "title", n.title(), "summary", n.summary()))
				.toList());
		root.put("myHoldings", myHoldings);

		return new SnapshotPayload(
				today,
				tossClient != null && tossClient.isConfigured() ? ReportDataSource.TOSS_AND_KIS : ReportDataSource.KIS_ONLY,
				root,
				dashboard.summary().netWorth(),
				dashboard.summary().dayChange() == null ? null : dashboard.summary().dayChange().netWorthChange(),
				benchmarkLines);
	}

	/** Anonymizes portfolio data: excludes account names, institution names, and account numbers. */
	private SnapshotPayload buildAnonymizedPortfolioSnapshot() {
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

		InvestorProfile profile = profileRepository == null
				? null
				: txTemplate.execute(s -> profileRepository.findById(InvestorProfile.SINGLETON_ID).orElse(null));

		Map<String, Object> root = new LinkedHashMap<>();
		root.put("asOfDate", today.toString());
		root.put("summary", dashboard.summary());
		root.put("performance", dashboard.performance());
		root.put("allocation", dashboard.allocation());
		root.put("exposure", dashboard.exposure());
		root.put("fxRates", dashboard.freshness().fxRates());
		root.put("accountsByType", anonymizedAccounts);
		root.put("holdings", holdings);
		if (profile != null) {
			Map<String, Object> p = new LinkedHashMap<>();
			p.put("monthlyContributionKrw", profile.getMonthlyContributionKrw());
			p.put("horizon", profile.getHorizon().name());
			p.put("riskTolerance", profile.getRiskTolerance().name());
			if (StringUtils.hasText(profile.getInvestmentGoal())) {
				p.put("investmentGoal", profile.getInvestmentGoal());
			}
			root.put("investorProfile", p);
		}

		return new SnapshotPayload(
				today,
				anyToss ? ReportDataSource.TOSS_AND_KIS : ReportDataSource.KIS_ONLY,
				root,
				dashboard.summary().netWorth(),
				dashboard.summary().dayChange() == null ? null : dashboard.summary().dayChange().netWorthChange(),
				List.of());
	}

	private void sendCoachBriefingToDiscord(
			Long reportId, ReportType type, SnapshotPayload snapshot, StructuredReportContent content) {
		EventType eventType = switch (type) {
			case MORNING_BRIEF -> EventType.MORNING_BRIEF;
			case DAILY_BRIEF -> EventType.DAILY_BRIEF;
			case WEEKLY -> EventType.WEEKLY_REPORT;
			case ON_DEMAND -> EventType.ON_DEMAND_REPORT;
		};
		String prefix = switch (type) {
			case MORNING_BRIEF -> "🌅 [출근길 모닝 브리핑] ";
			case DAILY_BRIEF -> "💬 [퇴근길 투자 코치] ";
			case WEEKLY -> "☕ [주말 투자 코치] ";
			case ON_DEMAND -> "🧑‍💼 [전담 투자 코치 브리핑] ";
		};
		int color = switch (type) {
			case MORNING_BRIEF -> DiscordNotificationSender.COLOR_MORNING_CYAN;
			case DAILY_BRIEF -> snapshot.dayNetWorthChange() != null && snapshot.dayNetWorthChange().signum() < 0
					? DiscordNotificationSender.COLOR_LOSS_BLUE
					: DiscordNotificationSender.COLOR_GAIN_RED;
			default -> DiscordNotificationSender.COLOR_REPORT_EMERALD;
		};

		List<EmbedField> fields = new ArrayList<>();
		if (type == ReportType.MORNING_BRIEF) {
			if (!snapshot.benchmarkLines().isEmpty()) {
				fields.add(new EmbedField("🇺🇸 간밤 미국 마켓 마감", String.join("\n", snapshot.benchmarkLines()), false));
			} else if (StringUtils.hasText(content.marketContext())) {
				fields.add(new EmbedField("🇺🇸 간밤 글로벌·한국 개장 전 흐름", content.marketContext(), false));
			}
			if (!content.riskAlerts().isEmpty()) {
				StringBuilder news = new StringBuilder();
				for (RiskAlert item : content.riskAlerts()) {
					news.append("• **").append(item.title()).append("**: ").append(item.detail()).append("\n");
				}
				fields.add(new EmbedField("📰 밤새 핵심 이슈", news.toString().trim(), false));
			}
			if (!content.holdingAnalyses().isEmpty()) {
				StringBuilder watch = new StringBuilder();
				for (HoldingAnalysis h : content.holdingAnalyses()) {
					watch.append("• **").append(h.name()).append("** (`").append(h.stance()).append("`): ")
							.append(h.summary());
					if (StringUtils.hasText(h.watchPoint())) {
						watch.append(" → ").append(h.watchPoint());
					}
					watch.append("\n");
				}
				fields.add(new EmbedField("🎯 내 보유 종목 개장 전 포인트", watch.toString().trim(), false));
			}
		} else {
			if (snapshot.netWorthKrw() != null) {
				NumberFormat nf = NumberFormat.getInstance(Locale.KOREA);
				String nw = "₩" + nf.format(snapshot.netWorthKrw());
				if (snapshot.dayNetWorthChange() != null) {
					String sign = snapshot.dayNetWorthChange().signum() > 0 ? "+" : "";
					nw += " (전일 대비 %s₩%s)".formatted(sign, nf.format(snapshot.dayNetWorthChange()));
				}
				fields.add(new EmbedField("💰 내 현재 순자산", nw, false));
			}
			if (!content.holdingAnalyses().isEmpty()) {
				StringBuilder points = new StringBuilder();
				for (HoldingAnalysis h : content.holdingAnalyses()) {
					points.append("• **").append(h.name()).append("** (`").append(h.stance()).append("`): ")
							.append(h.summary()).append("\n");
				}
				fields.add(new EmbedField("👀 코치가 본 핵심 포인트", points.toString().trim(), false));
			}
		}

		if (!content.actionChecklist().isEmpty()) {
			StringBuilder actions = new StringBuilder();
			for (String item : content.actionChecklist()) {
				actions.append("• ").append(item).append("\n");
			}
			fields.add(new EmbedField(
					type == ReportType.MORNING_BRIEF ? "☕ 출근길 코치의 한마디" : "🧭 코치의 추천 액션",
					actions.toString().trim(),
					false));
		}

		discordSender.send(new DiscordEmbedMessage(
				eventType,
				null,
				reportId,
				prefix + snapshot.reportDate() + " — " + content.headline(),
				content.overallSummary(),
				color,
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

	private record UsBenchmarkSpec(String symbol, String label, Market market) {
	}

	private record SnapshotPayload(
			LocalDate reportDate,
			ReportDataSource dataSource,
			Map<String, Object> payload,
			BigDecimal netWorthKrw,
			BigDecimal dayNetWorthChange,
			List<String> benchmarkLines
	) {
	}
}
