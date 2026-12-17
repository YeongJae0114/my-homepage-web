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
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.AiReportPageResponse;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.AiReportSummaryResponse;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.HoldingAnalysis;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.RiskAlert;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.StructuredReportContent;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.AccountSummary;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.DashboardResponse;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.Holding;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.InstrumentInsightResponse;
import com.myhome.backend.domain.portfolio.entity.Account.AccountType;
import com.myhome.backend.domain.portfolio.entity.AiReport;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportDataSource;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportStatus;
import com.myhome.backend.domain.portfolio.entity.AiReport.ReportType;
import com.myhome.backend.domain.portfolio.entity.Instrument;
import com.myhome.backend.domain.portfolio.entity.Instrument.AssetClass;
import com.myhome.backend.domain.portfolio.entity.Instrument.Market;
import com.myhome.backend.domain.portfolio.entity.InvestorProfile;
import com.myhome.backend.domain.portfolio.entity.NotificationLog.EventType;
import com.myhome.backend.domain.portfolio.repository.AiReportRepository;
import com.myhome.backend.domain.portfolio.repository.InstrumentRepository;
import com.myhome.backend.domain.portfolio.repository.InvestorProfileRepository;
import jakarta.annotation.PreDestroy;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Slf4j
@Service
public class AiReportServiceImpl implements AiReportService {

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
	};
	private static final Set<AssetClass> SAFE_ASSET_CLASSES = EnumSet.of(AssetClass.BOND, AssetClass.CASH_LIKE);
	private static final BigDecimal DC_RISK_WARNING_THRESHOLD = new BigDecimal("68.0");
	private static final Duration NEWS_DEDUP_WINDOW = Duration.ofHours(48);
	private static final Duration BRIEFING_MEMORY_WINDOW = Duration.ofDays(7);
	private static final int MAX_MEMORY_BRIEFINGS = 3;
	private static final LocalDate MIN_FILTER_DATE = LocalDate.of(2000, 1, 1);
	private static final LocalDate MAX_FILTER_DATE = LocalDate.of(2999, 12, 31);

	private static final List<UsBenchmarkSpec> US_BENCHMARKS = List.of(
			new UsBenchmarkSpec("SPY", "미국 S&P500 지수", Market.AMEX),
			new UsBenchmarkSpec("QQQ", "미국 나스닥100 지수", Market.NASDAQ),
			new UsBenchmarkSpec("SOXX", "미국 반도체 지수", Market.NASDAQ),
			new UsBenchmarkSpec("TLT", "미국 장기국채", Market.NASDAQ));

	private static final List<KrBenchmarkSpec> KR_BENCHMARKS = List.of(
			new KrBenchmarkSpec("069500", "코스피200 지수"),
			new KrBenchmarkSpec("229200", "코스닥150 지수"));

	private static final Set<String> STOP_WORDS = Set.of(
			"the", "and", "for", "with", "from", "after", "amid", "into", "over", "that", "this", "will",
			"says", "say", "new", "more", "than", "stocks", "stock", "market", "markets", "shares",
			"오늘", "내일", "어제", "최근", "전망", "속보", "마감", "뉴욕", "증시", "시장", "투자", "기자", "관련");

	private final AiReportRepository reportRepository;
	private final InvestorProfileRepository profileRepository;
	private final InstrumentRepository instrumentRepository;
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
			InstrumentRepository instrumentRepository,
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
		this(reportRepository, profileRepository, instrumentRepository, dashboardService, insightService, geminiClient,
				kisClient, tossClient, newsRssClient, discordSender,
				integrationStatus, new TransactionTemplate(transactionManager), Clock.systemUTC(), true);
	}

	AiReportServiceImpl(
			AiReportRepository reportRepository,
			InvestorProfileRepository profileRepository,
			InstrumentRepository instrumentRepository,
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
		this.instrumentRepository = instrumentRepository;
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

	@EventListener(ApplicationReadyEvent.class)
	void recoverStuckGeneratingReports() {
		Instant now = clock.instant();
		txTemplate.executeWithoutResult(status -> {
			List<AiReport> stuck = reportRepository.findByStatus(ReportStatus.GENERATING);
			if (!stuck.isEmpty()) {
				for (AiReport report : stuck) {
					report.fail("서버 재시작으로 중단되었습니다. 다시 생성해 주세요.", now);
				}
				log.warn("Recovered {} stuck GENERATING AI report(s) on startup.", stuck.size());
			}
		});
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
	public AiReportPageResponse getReportsPage(String category, LocalDate fromDate, LocalDate toDate, int page, int size) {
		if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "시작일이 종료일보다 늦을 수 없습니다.");
		}
		int safePage = Math.max(0, page);
		int safeSize = Math.max(1, Math.min(50, size));
		LocalDate effectiveFrom = fromDate != null ? fromDate : MIN_FILTER_DATE;
		LocalDate effectiveTo = toDate != null ? toDate : MAX_FILTER_DATE;
		List<ReportType> filterTypes = reportTypesForCategory(category);

		return txTemplate.execute(status -> {
			Page<AiReport> slice = reportRepository.findByReportTypeInAndReportDateBetweenOrderByCreatedAtDesc(
					filterTypes, effectiveFrom, effectiveTo, PageRequest.of(safePage, safeSize));
			List<AiReportSummaryResponse> items = slice.getContent().stream()
					.map(AiReportSummaryResponse::from)
					.toList();

			Map<String, Long> categoryCounts = new LinkedHashMap<>();
			categoryCounts.put("ALL", 0L);
			categoryCounts.put("US", 0L);
			categoryCounts.put("KR", 0L);
			categoryCounts.put("WEEKLY", 0L);

			List<Object[]> rawCounts = reportRepository.countByReportTypeBetween(effectiveFrom, effectiveTo);
			for (Object[] row : rawCounts) {
				if (row == null || row.length < 2 || row[0] == null || row[1] == null) {
					continue;
				}
				ReportType type = (ReportType) row[0];
				long count = ((Number) row[1]).longValue();
				categoryCounts.merge("ALL", count, Long::sum);
				switch (type) {
					case MORNING_BRIEF -> categoryCounts.merge("US", count, Long::sum);
					case DAILY_BRIEF -> categoryCounts.merge("KR", count, Long::sum);
					case WEEKLY, ON_DEMAND -> categoryCounts.merge("WEEKLY", count, Long::sum);
				}
			}

			return new AiReportPageResponse(
					items,
					slice.getNumber(),
					slice.getSize(),
					slice.getTotalElements(),
					slice.getTotalPages(),
					slice.hasNext(),
					categoryCounts);
		});
	}

	private static List<ReportType> reportTypesForCategory(String category) {
		if (category == null || category.isBlank()) {
			return List.of(ReportType.values());
		}
		return switch (category.trim().toUpperCase(Locale.ROOT)) {
			case "US", "MORNING", "MORNING_BRIEF" -> List.of(ReportType.MORNING_BRIEF);
			case "KR", "DAILY", "DAILY_BRIEF" -> List.of(ReportType.DAILY_BRIEF);
			case "WEEKLY", "ON_DEMAND" -> List.of(ReportType.WEEKLY, ReportType.ON_DEMAND);
			default -> List.of(ReportType.values());
		};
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
				completeReport(reportId, effectiveType, notifyDiscord, false);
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
		AiReport created;
		try {
			Instant now = clock.instant();
			LocalDate today = LocalDate.ofInstant(now, SEOUL);
			created = txTemplate.execute(status -> reportRepository.save(AiReport.builder()
					.reportDate(today)
					.reportType(type)
					.status(ReportStatus.GENERATING)
					.modelName(geminiClient.modelName())
					.marketDataSource(tossClient.isConfigured() ? ReportDataSource.TOSS_AND_KIS : ReportDataSource.KIS_ONLY)
					.createdAt(now)
					.build()));
		} catch (RuntimeException exception) {
			generating.set(false);
			throw exception;
		}

		Long reportId = created.getId();
		Runnable job = () -> {
			try {
				log.info("Starting scheduled {} report generation (reportId={}).", type, reportId);
				completeReport(reportId, type, true, true);
			} finally {
				generating.set(false);
			}
		};

		// Offload from Spring's single @Scheduled thread so slow external APIs never block other cron jobs.
		if (asyncExecution) {
			try {
				executor.submit(job);
			} catch (RuntimeException exception) {
				generating.set(false);
				throw exception;
			}
		} else {
			job.run();
		}
	}

	private void completeReport(Long reportId, ReportType reportType, boolean notifyDiscord, boolean scheduled) {
		try {
			SnapshotPayload snapshot = reportType == ReportType.MORNING_BRIEF
					? buildMorningCommuteSnapshot()
					: buildAnonymizedPortfolioSnapshot(reportType);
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
			log.info("Completed {} report #{} (model={}, discord={}).", reportType, reportId, generated.modelUsed(), notifyDiscord);
		} catch (RuntimeException exception) {
			log.warn("AI report #{} ({}) generation failed: {}", reportId, reportType, exception.getMessage());
			Instant completedAt = clock.instant();
			txTemplate.executeWithoutResult(status -> reportRepository.findById(reportId).ifPresent(entity ->
					entity.fail(exception.getMessage(), completedAt)));
			if (scheduled && notifyDiscord && discordSender.isConfigured()) {
				String reason = exception.getMessage() == null ? "알 수 없는 오류" : exception.getMessage();
				String koreanType = switch (reportType) {
					case MORNING_BRIEF -> "미국 증시 브리핑";
					case DAILY_BRIEF -> "한국 증시 브리핑";
					case WEEKLY -> "주말 전략 편지";
					case ON_DEMAND -> "종합 코칭";
				};
				discordSender.send(new DiscordEmbedMessage(
						EventType.SYSTEM_ERROR,
						null,
						reportId,
						"⚠️ 예약 브리핑(" + koreanType + ") 생성 실패",
						"재시도 및 대체 모델 전환 후에도 생성하지 못했습니다.\n원인: " + reason,
						DiscordNotificationSender.COLOR_WARNING_AMBER,
						List.of()), false);
			}
		}
	}

	SnapshotPayload buildMorningCommuteSnapshot() {
		DashboardResponse dashboard = dashboardService.getDashboard("1M");
		Instant now = clock.instant();
		LocalDate today = LocalDate.ofInstant(now, SEOUL);
		BriefingMemory memory = loadRecentBriefingMemory(ReportType.MORNING_BRIEF, now);

		List<Map<String, Object>> benchmarks = new ArrayList<>();
		List<String> benchmarkLines = new ArrayList<>();
		if (kisClient != null && kisClient.isConfigured()) {
			for (int i = 0; i < US_BENCHMARKS.size(); i++) {
				UsBenchmarkSpec spec = US_BENCHMARKS.get(i);
				if (i > 0) {
					pauseQuietly(350L);
				}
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
						benchmarkLines.add("• %s: %s달러%s".formatted(spec.label(), q.price().stripTrailingZeros().toPlainString(), pct));
					}
				} catch (RuntimeException exception) {
					log.debug("Skipping US benchmark {}: {}", spec.symbol(), exception.getMessage());
				}
			}
		}

		List<String> holdingNames = dashboard.holdings().stream().map(Holding::name).distinct().toList();
		List<NewsHeadline> rawHeadlines = newsRssClient == null ? List.of() : newsRssClient.fetchUsMarketHeadlines(holdingNames);
		ClassifiedNews newsResult = classifyFreshVsOngoingHeadlines(rawHeadlines, memory.priorTopicSignatures());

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
			item.put("avgPriceLocal", h.avgPriceLocal());
			item.put("currentPriceLocal", h.closePrice());
			item.put("returnRatePct", h.returnRate());
			item.put("weightPct", h.weightPercent());
			myHoldings.add(item);
		}

		Map<String, Object> root = new LinkedHashMap<>();
		root.put("asOfDate", today.toString());
		root.put("dayOfWeek", today.getDayOfWeek().name());
		root.put("dailyFocusAngle", focusAngleFor(today.getDayOfWeek(), ReportType.MORNING_BRIEF));
		root.put("usBenchmarks", benchmarks);
		root.put("fxRates", dashboard.freshness().fxRates());
		root.put("brandNewHeadlines", newsResult.brandNew().stream()
				.limit(10)
				.map(n -> Map.of("source", n.source(), "title", n.title(), "summary", n.summary()))
				.toList());
		if (!newsResult.ongoingFollowUps().isEmpty()) {
			root.put("ongoingFollowUpHeadlines", newsResult.ongoingFollowUps().stream()
					.limit(3)
					.map(n -> Map.of("source", n.source(), "title", n.title(), "summary", n.summary()))
					.toList());
		}
		root.put("newsDeduplicationMeta", Map.of(
				"brandNewCount", newsResult.brandNew().size(),
				"ongoingFollowUpCount", newsResult.ongoingFollowUps().size(),
				"sameRunDuplicateDropped", newsResult.sameRunDuplicateDropped(),
				"allHeadlinesReused", newsResult.allReused()));
		root.put("myHoldings", myHoldings);

		Map<String, Object> dcRisk = computeDcRiskSummary(dashboard);
		if (dcRisk != null) {
			root.put("dcRiskSummary", dcRisk);
		}
		Map<String, Object> profileMap = loadInvestorProfileMap();
		if (profileMap != null) {
			root.put("investorProfile", profileMap);
		}
		if (!memory.previousBriefings().isEmpty()) {
			root.put("alreadyCoveredBriefings", memory.previousBriefings());
		}

		return new SnapshotPayload(
				today,
				tossClient != null && tossClient.isConfigured() ? ReportDataSource.TOSS_AND_KIS : ReportDataSource.KIS_ONLY,
				root,
				dashboard.summary().netWorth(),
				dashboard.summary().dayChange() == null ? null : dashboard.summary().dayChange().netWorthChange(),
				benchmarkLines);
	}

	/** Anonymizes portfolio data: excludes account names, institution names, and account numbers. */
	SnapshotPayload buildAnonymizedPortfolioSnapshot(ReportType reportType) {
		String attrPeriod = reportType == ReportType.WEEKLY ? "1W" : "1D";
		DashboardResponse dashboard = dashboardService.getDashboard("3M", attrPeriod);
		Instant now = clock.instant();
		LocalDate today = LocalDate.ofInstant(now, SEOUL);
		BriefingMemory memory = loadRecentBriefingMemory(reportType, now);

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

		List<Map<String, Object>> krBenchmarks = new ArrayList<>();
		List<String> krBenchmarkLines = new ArrayList<>();
		if (reportType == ReportType.DAILY_BRIEF && kisClient != null && kisClient.isConfigured()) {
			NumberFormat nf = NumberFormat.getInstance(Locale.KOREA);
			for (int i = 0; i < KR_BENCHMARKS.size(); i++) {
				KrBenchmarkSpec spec = KR_BENCHMARKS.get(i);
				if (i > 0) {
					pauseQuietly(350L);
				}
				try {
					KisQuote q = kisClient.fetchDomesticQuote(spec.symbol());
					if (q != null && q.price() != null) {
						Map<String, Object> row = new LinkedHashMap<>();
						row.put("symbol", spec.symbol());
						row.put("label", spec.label());
						row.put("closeKrw", q.price());
						row.put("dailyChangePct", q.dailyChangePct());
						krBenchmarks.add(row);
						String pct = q.dailyChangePct() == null ? ""
								: " (%s%s%%)".formatted(q.dailyChangePct().signum() > 0 ? "+" : "", q.dailyChangePct().toPlainString());
						krBenchmarkLines.add("• %s: %s원%s".formatted(spec.label(), nf.format(q.price()), pct));
					}
				} catch (RuntimeException exception) {
					log.debug("Skipping KR benchmark {}: {}", spec.symbol(), exception.getMessage());
				}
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

		Map<String, Object> root = new LinkedHashMap<>();
		root.put("asOfDate", today.toString());
		root.put("dayOfWeek", today.getDayOfWeek().name());
		root.put("dailyFocusAngle", focusAngleFor(today.getDayOfWeek(), reportType));
		if (!krBenchmarks.isEmpty()) {
			root.put("krBenchmarks", krBenchmarks);
		}
		root.put("summary", dashboard.summary());
		if (dashboard.attribution() != null) {
			Map<String, Object> attr = new LinkedHashMap<>();
			attr.put("period", dashboard.attribution().period());
			attr.put("baseDate", dashboard.attribution().baseDate().toString());
			attr.put("clampedToTrackingStart", dashboard.attribution().clampedToTrackingStart());
			attr.put("netWorthChangeKrw", dashboard.attribution().netWorthChange());
			attr.put("netContributionKrw", dashboard.attribution().netContribution());
			attr.put("marketGainKrw", dashboard.attribution().marketGain());
			attr.put("incomeGainKrw", dashboard.attribution().incomeGain());
			attr.put("returnRatePct", dashboard.attribution().returnRate());
			attr.put("topHoldingContributors", dashboard.attribution().holdings().stream()
					.map(hc -> Map.of(
							"symbol", hc.symbol(),
							"name", hc.name(),
							"contributionKrw", hc.contributionKrw(),
							"returnRatePct", hc.returnRate() == null ? BigDecimal.ZERO : hc.returnRate()))
					.toList());
			root.put("periodAttribution", attr);
		}
		root.put("performance", dashboard.performance());
		root.put("allocation", dashboard.allocation());
		root.put("exposure", dashboard.exposure());
		root.put("fxRates", dashboard.freshness().fxRates());
		root.put("accountsByType", anonymizedAccounts);
		Map<String, Object> dcRisk = computeDcRiskSummary(dashboard);
		if (dcRisk != null) {
			root.put("dcRiskSummary", dcRisk);
		}
		root.put("holdings", holdings);
		if (reportType == ReportType.DAILY_BRIEF && newsRssClient != null) {
			List<String> holdingNames = dashboard.holdings().stream().map(Holding::name).distinct().toList();
			List<NewsHeadline> rawKr = newsRssClient.fetchKrMarketHeadlines(holdingNames);
			ClassifiedNews krNewsResult = classifyFreshVsOngoingHeadlines(rawKr, memory.priorTopicSignatures());
			if (!krNewsResult.brandNew().isEmpty()) {
				root.put("brandNewKrHeadlines", krNewsResult.brandNew().stream()
						.limit(8)
						.map(n -> Map.of("source", n.source(), "title", n.title(), "summary", n.summary()))
						.toList());
			}
			if (!krNewsResult.ongoingFollowUps().isEmpty()) {
				root.put("ongoingFollowUpHeadlines", krNewsResult.ongoingFollowUps().stream()
						.limit(3)
						.map(n -> Map.of("source", n.source(), "title", n.title(), "summary", n.summary()))
						.toList());
			}
			root.put("newsDeduplicationMeta", Map.of(
					"brandNewCount", krNewsResult.brandNew().size(),
					"ongoingFollowUpCount", krNewsResult.ongoingFollowUps().size(),
					"sameRunDuplicateDropped", krNewsResult.sameRunDuplicateDropped(),
					"allHeadlinesReused", krNewsResult.allReused()));
		}
		Map<String, Object> profileMap = loadInvestorProfileMap();
		if (profileMap != null) {
			root.put("investorProfile", profileMap);
		}
		if (!memory.previousBriefings().isEmpty()) {
			root.put("alreadyCoveredBriefings", memory.previousBriefings());
		}

		return new SnapshotPayload(
				today,
				anyToss ? ReportDataSource.TOSS_AND_KIS : ReportDataSource.KIS_ONLY,
				root,
				dashboard.summary().netWorth(),
				dashboard.summary().dayChange() == null ? null : dashboard.summary().dayChange().netWorthChange(),
				krBenchmarkLines);
	}

	private Map<String, Object> computeDcRiskSummary(DashboardResponse dashboard) {
		if (instrumentRepository == null || dashboard.accounts().isEmpty()) {
			return null;
		}
		BigDecimal dcTotalKrw = BigDecimal.ZERO;
		for (AccountSummary acc : dashboard.accounts()) {
			if (acc.accountType() == AccountType.IRP) {
				dcTotalKrw = dcTotalKrw.add(acc.valueKrw());
			}
		}
		if (dcTotalKrw.signum() <= 0) {
			return null;
		}
		Map<Long, AccountSummary> accountMap = dashboard.accounts().stream()
				.collect(Collectors.toMap(AccountSummary::id, Function.identity(), (a, b) -> a));
		Map<Long, Instrument> instrumentMap = txTemplate.execute(status -> instrumentRepository.findAll().stream()
				.collect(Collectors.toMap(Instrument::getId, Function.identity(), (a, b) -> a)));

		BigDecimal dcRiskHoldingsKrw = BigDecimal.ZERO;
		for (Holding h : dashboard.holdings()) {
			AccountSummary acc = accountMap.get(h.accountId());
			if (acc != null && acc.accountType() == AccountType.IRP) {
				Instrument inst = instrumentMap == null ? null : instrumentMap.get(h.instrumentId());
				boolean isSafe = inst != null && SAFE_ASSET_CLASSES.contains(inst.getUnderlyingAssetClass());
				if (!isSafe) {
					dcRiskHoldingsKrw = dcRiskHoldingsKrw.add(h.marketValueKrw());
				}
			}
		}
		BigDecimal dcRiskPct = dcRiskHoldingsKrw.multiply(BigDecimal.valueOf(100))
				.divide(dcTotalKrw, 1, RoundingMode.HALF_UP);
		BigDecimal dcSafePct = BigDecimal.valueOf(100).subtract(dcRiskPct);
		boolean warning = dcRiskPct.compareTo(DC_RISK_WARNING_THRESHOLD) >= 0;

		Map<String, Object> dcMap = new LinkedHashMap<>();
		dcMap.put("dcTotalKrw", dcTotalKrw);
		dcMap.put("dcRiskAssetPct", dcRiskPct);
		dcMap.put("dcSafeAssetPct", dcSafePct);
		dcMap.put("legalRiskAssetLimitPct", 70);
		dcMap.put("dcRiskLimitWarning", warning);
		return dcMap;
	}

	private Map<String, Object> loadInvestorProfileMap() {
		if (profileRepository == null) {
			return null;
		}
		InvestorProfile profile = txTemplate.execute(s -> profileRepository.findById(InvestorProfile.SINGLETON_ID).orElse(null));
		if (profile == null) {
			return null;
		}
		Map<String, Object> p = new LinkedHashMap<>();
		p.put("monthlyContributionKrw", profile.getMonthlyContributionKrw());
		p.put("horizon", profile.getHorizon().name());
		p.put("riskTolerance", profile.getRiskTolerance().name());
		if (StringUtils.hasText(profile.getInvestmentGoal())) {
			p.put("investmentGoal", profile.getInvestmentGoal());
		}
		return p;
	}

	private BriefingMemory loadRecentBriefingMemory(ReportType currentType, Instant now) {
		List<AiReport> recent = txTemplate.execute(status -> reportRepository.findTop20ByOrderByCreatedAtDesc());
		if (recent == null || recent.isEmpty()) {
			return new BriefingMemory(List.of(), List.of());
		}

		Instant newsCutoff = now.minus(NEWS_DEDUP_WINDOW);
		Instant memoryCutoff = now.minus(BRIEFING_MEMORY_WINDOW);
		List<TopicSignature> priorSignatures = new ArrayList<>();
		List<AiReport> readyRecent = recent.stream()
				.filter(r -> r.getStatus() == ReportStatus.READY)
				.toList();

		// Layer 1: Extract every RSS headline AND covered report topic from the past 48h (across both US & KR briefs)
		int scannedForNews = 0;
		for (AiReport r : readyRecent) {
			if (r.getCreatedAt() == null || r.getCreatedAt().isBefore(newsCutoff)) {
				continue;
			}
			if (scannedForNews >= 6) {
				break;
			}
			scannedForNews++;
			extractPriorTopicSignatures(r.getInputSnapshotJson(), r.getContentJson(), r.getHeadline(), priorSignatures);
		}

		// Layer 2: Pick up to 3 recent briefings (prioritize same market type, then latest cross-market)
		List<AiReport> memoryCandidates = new ArrayList<>();
		for (AiReport r : readyRecent) {
			if (r.getCreatedAt() == null || r.getCreatedAt().isBefore(memoryCutoff)) {
				continue;
			}
			if (r.getReportType() == currentType) {
				memoryCandidates.add(r);
			}
		}
		for (AiReport r : readyRecent) {
			if (r.getCreatedAt() == null || r.getCreatedAt().isBefore(memoryCutoff)) {
				continue;
			}
			if (r.getReportType() != currentType && memoryCandidates.stream().noneMatch(x -> x.getId().equals(r.getId()))) {
				memoryCandidates.add(r);
			}
		}

		List<Map<String, Object>> previousBriefings = new ArrayList<>();
		for (AiReport r : memoryCandidates.stream().limit(MAX_MEMORY_BRIEFINGS).toList()) {
			Map<String, Object> item = new LinkedHashMap<>();
			item.put("reportDate", r.getReportDate().toString());
			item.put("reportType", r.getReportType().name());
			item.put("headline", r.getHeadline() == null ? "" : r.getHeadline());
			if (StringUtils.hasText(r.getContentJson())) {
				try {
					StructuredReportContent parsed = JSON.readValue(r.getContentJson(), StructuredReportContent.class);
					if (parsed != null) {
						if (parsed.riskAlerts() != null && !parsed.riskAlerts().isEmpty()) {
							item.put("coveredTopics", parsed.riskAlerts().stream()
									.map(RiskAlert::title)
									.filter(StringUtils::hasText)
									.limit(4)
									.toList());
						}
						if (parsed.actionChecklist() != null && !parsed.actionChecklist().isEmpty()) {
							item.put("previousActions", parsed.actionChecklist().stream().limit(3).toList());
						}
					}
				} catch (RuntimeException ignored) {
				}
			}
			previousBriefings.add(item);
		}
		return new BriefingMemory(priorSignatures, previousBriefings);
	}

	static void extractPriorTopicSignatures(
			String snapshotJson, String contentJson, String reportHeadline, List<TopicSignature> target) {
		if (StringUtils.hasText(reportHeadline)) {
			target.add(signatureOf(reportHeadline));
		}
		if (StringUtils.hasText(snapshotJson)) {
			try {
				Map<String, Object> root = JSON.readValue(snapshotJson, MAP_TYPE);
				if (root != null) {
					for (String key : List.of("overnightHeadlines", "krMarketHeadlines", "brandNewHeadlines",
							"brandNewKrHeadlines", "ongoingFollowUpHeadlines")) {
						Object listObj = root.get(key);
						if (!(listObj instanceof List<?> list)) {
							continue;
						}
						for (Object entry : list) {
							if (entry instanceof Map<?, ?> map && map.get("title") != null) {
								String title = map.get("title").toString();
								String summary = map.get("summary") == null ? "" : map.get("summary").toString();
								if (StringUtils.hasText(title)) {
									target.add(signatureOf(title + " " + summary));
								}
							}
						}
					}
				}
			} catch (RuntimeException ignored) {
			}
		}
		if (StringUtils.hasText(contentJson)) {
			try {
				StructuredReportContent parsed = JSON.readValue(contentJson, StructuredReportContent.class);
				if (parsed != null && parsed.riskAlerts() != null) {
					for (RiskAlert alert : parsed.riskAlerts()) {
						if (StringUtils.hasText(alert.title())) {
							target.add(signatureOf(alert.title() + " " + (alert.detail() == null ? "" : alert.detail())));
						}
					}
				}
			} catch (RuntimeException ignored) {
			}
		}
	}

	/**
	 * Classifies incoming headlines into truly brand-new stories vs ongoing follow-up stories whose topic
	 * was already covered in the past 48h (supports exact title, token overlap, AND cross-lingual EN/KR macro topics),
	 * and removes within-run near-duplicate articles across outlets.
	 */
	static ClassifiedNews classifyFreshVsOngoingHeadlines(
			List<NewsHeadline> candidates, List<TopicSignature> priorSignatures) {
		if (candidates == null || candidates.isEmpty()) {
			return new ClassifiedNews(List.of(), List.of(), 0, false);
		}
		List<NewsHeadline> brandNew = new ArrayList<>();
		List<TopicSignature> acceptedNewSignatures = new ArrayList<>();
		List<NewsHeadline> ongoing = new ArrayList<>();
		List<TopicSignature> acceptedOngoingSignatures = new ArrayList<>();
		int sameRunDropped = 0;

		for (NewsHeadline item : candidates) {
			TopicSignature sig = signatureOf(item.title() + " " + item.summary());
			boolean alreadyCoveredBefore = priorSignatures != null
					&& priorSignatures.stream().anyMatch(prior -> isSimilarTopic(sig, prior));

			if (alreadyCoveredBefore) {
				boolean dupWithinOngoing = acceptedOngoingSignatures.stream().anyMatch(seen -> isSimilarTopic(sig, seen));
				if (dupWithinOngoing) {
					sameRunDropped++;
				} else {
					ongoing.add(item);
					acceptedOngoingSignatures.add(sig);
				}
			} else {
				boolean dupWithinNew = acceptedNewSignatures.stream().anyMatch(seen -> isSimilarTopic(sig, seen));
				if (dupWithinNew) {
					sameRunDropped++;
				} else {
					brandNew.add(item);
					acceptedNewSignatures.add(sig);
				}
			}
		}

		boolean allReused = brandNew.isEmpty() && !ongoing.isEmpty();
		return new ClassifiedNews(brandNew, ongoing, sameRunDropped, allReused);
	}

	static boolean isSimilarTopic(TopicSignature a, TopicSignature b) {
		if (a.normalizedFull().isEmpty() || b.normalizedFull().isEmpty()) {
			return false;
		}
		if (a.normalizedFull().equals(b.normalizedFull())) {
			return true;
		}
		// 1. Cross-lingual macro topic match (e.g., WSJ "Fed holds interest rates" vs Hankyung "미 연준 기준금리 동결")
		if (!a.macroTags().isEmpty() && !b.macroTags().isEmpty()) {
			long sharedTags = a.macroTags().stream().filter(b.macroTags()::contains).count();
			if (sharedTags >= 2) {
				return true;
			}
		}
		// 2. Significant word token overlap (same-language paraphrased titles)
		if (!a.tokens().isEmpty() && !b.tokens().isEmpty()) {
			long shared = a.tokens().stream().filter(b.tokens()::contains).count();
			int minSize = Math.min(a.tokens().size(), b.tokens().size());
			int unionSize = a.tokens().size() + b.tokens().size() - (int) shared;
			double overlapMin = minSize == 0 ? 0.0 : (double) shared / minSize;
			double jaccard = unionSize == 0 ? 0.0 : (double) shared / unionSize;
			if (shared >= 2 && (overlapMin >= 0.50 || jaccard >= 0.35)) {
				return true;
			}
		}
		return false;
	}

	static TopicSignature signatureOf(String raw) {
		if (!StringUtils.hasText(raw)) {
			return new TopicSignature("", Set.of(), Set.of());
		}
		String lower = raw.toLowerCase(Locale.ROOT);
		String normalizedFull = lower.replaceAll("[^a-z0-9가-힣]", "");

		Set<String> tokens = new LinkedHashSet<>();
		for (String part : lower.split("[^a-z0-9가-힣]+")) {
			if (part.length() >= 2 && !STOP_WORDS.contains(part)) {
				tokens.add(part);
			}
		}

		Set<String> tags = new LinkedHashSet<>();
		if (containsAny(lower, "fed", "fomc", "powell", "연준", "파월", "중앙은행")) tags.add("t:fed");
		if (containsAny(lower, "rate", "interest", "금리", "기준금리")) tags.add("t:rate");
		if (containsAny(lower, "cut", "lower", "인하")) tags.add("t:cut");
		if (containsAny(lower, "hold", "steady", "pause", "동결")) tags.add("t:hold");
		if (containsAny(lower, "inflation", "cpi", "pce", "물가", "인플레")) tags.add("t:inflation");
		if (containsAny(lower, "tariff", "trade war", "관세", "무역전쟁")) tags.add("t:tariff");
		if (containsAny(lower, "nvidia", "엔비디아")) tags.add("t:nvidia");
		if (containsAny(lower, "semiconductor", "chip", "soxx", "반도체", "하이닉스", "삼성전자")) tags.add("t:chip");
		if (containsAny(lower, "hyundai", "현대차", "현대자동차")) tags.add("t:hyundai");
		if (containsAny(lower, "robot", "humanoid", "로봇", "피지컬")) tags.add("t:robot");
		if (containsAny(lower, "treasury", "bond", "yield", "국채", "채권")) tags.add("t:bond");
		if (containsAny(lower, "oil", "crude", "opec", "유가", "원유")) tags.add("t:oil");
		if (containsAny(lower, "dollar", "won", "fx", "환율", "달러", "원화")) tags.add("t:fx");
		if (containsAny(lower, "job", "payroll", "unemployment", "고용", "실업")) tags.add("t:jobs");
		if (containsAny(lower, "bok", "한국은행", "한은")) tags.add("t:bok");
		if (containsAny(lower, "tesla", "테슬라")) tags.add("t:tesla");
		if (containsAny(lower, "apple", "애플")) tags.add("t:apple");
		return new TopicSignature(normalizedFull, tokens, tags);
	}

	private static boolean containsAny(String haystack, String... needles) {
		for (String n : needles) {
			if (haystack.contains(n)) {
				return true;
			}
		}
		return false;
	}

	static String normalizeHeadlineKey(String title) {
		if (!StringUtils.hasText(title)) {
			return "";
		}
		return title.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
	}

	static String focusAngleFor(DayOfWeek dayOfWeek, ReportType type) {
		if (type == ReportType.WEEKLY) {
			return "주간 종합: 한 주간 미장·국장 흐름 복기, 계좌(ISA/DC 70%) 균형 및 다음 주 적립 전략";
		}
		return switch (dayOfWeek) {
			case MONDAY -> "월요일 관점: 이번 주 핵심 거시 일정·환율·금리 방향성과 주초 수급 분위기";
			case TUESDAY -> "화요일 관점: 미국 빅테크·반도체·로봇 테마 흐름과 내 해외 노출 ETF 연동성";
			case WEDNESDAY -> "수요일 관점: 보유 종목별 단기 추세(20일선 이격도·60일 고점 낙폭·거래량 배수) 점검";
			case THURSDAY -> "목요일 관점: 한국 계좌 구조(ISA 절세·손익통산 효율 및 퇴직연금 DC 안전자산 30% 규정) 점검";
			case FRIDAY -> "금요일 관점: 한 주간 시장 대비 내 포트폴리오 상대 성과 복기와 주말 전 리스크 점검";
			case SATURDAY, SUNDAY -> "주말 관점: 단기 노이즈를 걷어낸 중장기 자산배분·적립 규율 점검";
		};
	}

	private static void pauseQuietly(long millis) {
		try {
			Thread.sleep(millis);
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
		}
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
			case MORNING_BRIEF -> "🇺🇸 [미장 브리핑] ";
			case DAILY_BRIEF -> "🇰🇷 [국장 브리핑] ";
			case WEEKLY -> "☕ [주말 전략 편지] ";
			case ON_DEMAND -> "🧑‍💼 [종합 투자 코치] ";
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
				fields.add(new EmbedField("🇺🇸 간밤 미국 시장 마감", String.join("\n", snapshot.benchmarkLines()), false));
			} else if (StringUtils.hasText(content.marketContext())) {
				fields.add(new EmbedField("🇺🇸 간밤 미국·글로벌 흐름", content.marketContext(), false));
			}
			if (!content.riskAlerts().isEmpty()) {
				StringBuilder news = new StringBuilder();
				for (RiskAlert item : content.riskAlerts()) {
					news.append("• **").append(item.title()).append("**: ").append(item.detail()).append("\n");
				}
				fields.add(new EmbedField("🆕 오늘 새로 나온 미국 소식", news.toString().trim(), false));
			}
			if (StringUtils.hasText(content.ongoingContextSummary())) {
				fields.add(new EmbedField("📌 이미 알고 있는 기존 흐름 정리", content.ongoingContextSummary(), false));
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
			if (type == ReportType.DAILY_BRIEF && !snapshot.benchmarkLines().isEmpty()) {
				fields.add(new EmbedField("🇰🇷 오늘 한국 시장 마감", String.join("\n", snapshot.benchmarkLines()), false));
			}
			if (snapshot.netWorthKrw() != null) {
				NumberFormat nf = NumberFormat.getInstance(Locale.KOREA);
				String nw = "₩" + nf.format(snapshot.netWorthKrw());
				if (snapshot.dayNetWorthChange() != null) {
					String sign = snapshot.dayNetWorthChange().signum() > 0 ? "+" : "";
					nw += " (전일 대비 %s₩%s)".formatted(sign, nf.format(snapshot.dayNetWorthChange()));
				}
				fields.add(new EmbedField("💰 내 현재 순자산", nw, false));
			}
			if (!content.riskAlerts().isEmpty()) {
				StringBuilder krNews = new StringBuilder();
				for (RiskAlert item : content.riskAlerts()) {
					krNews.append("• **").append(item.title()).append("**: ").append(item.detail()).append("\n");
				}
				fields.add(new EmbedField(
						type == ReportType.DAILY_BRIEF ? "🆕 오늘 새로 나온 한국 소식" : "🆕 이번 주 새로 체크할 변화",
						krNews.toString().trim(),
						false));
			}
			if (StringUtils.hasText(content.ongoingContextSummary())) {
				fields.add(new EmbedField("📌 이미 알고 있는 기존 흐름 정리", content.ongoingContextSummary(), false));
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

		if (StringUtils.hasText(content.finalEasySummary())) {
			fields.add(new EmbedField("📝 마지막 핵심 정리 (쉬운 3줄 요약)", content.finalEasySummary(), false));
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

	private record KrBenchmarkSpec(String symbol, String label) {
	}

	private record BriefingMemory(List<TopicSignature> priorTopicSignatures, List<Map<String, Object>> previousBriefings) {
	}

	record TopicSignature(String normalizedFull, Set<String> tokens, Set<String> macroTags) {
	}

	record ClassifiedNews(
			List<NewsHeadline> brandNew,
			List<NewsHeadline> ongoingFollowUps,
			int sameRunDuplicateDropped,
			boolean allReused
	) {
	}

	record SnapshotPayload(
			LocalDate reportDate,
			ReportDataSource dataSource,
			Map<String, Object> payload,
			BigDecimal netWorthKrw,
			BigDecimal dayNetWorthChange,
			List<String> benchmarkLines
	) {
	}
}
