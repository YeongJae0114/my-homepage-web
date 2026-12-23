package com.myhome.backend.domain.portfolio.service;

import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender.DiscordEmbedMessage;
import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender.EmbedField;
import com.myhome.backend.domain.portfolio.client.GeminiReportClient;
import com.myhome.backend.domain.portfolio.client.GeminiReportClient.GeneratedReport;
import com.myhome.backend.domain.portfolio.client.IntegrationStatus;
import com.myhome.backend.domain.portfolio.client.KisClient;
import com.myhome.backend.domain.portfolio.client.KisClient.KisDailyPrice;
import com.myhome.backend.domain.portfolio.client.KisClient.KisQuote;
import com.myhome.backend.domain.portfolio.client.MarketNewsRssClient;
import com.myhome.backend.domain.portfolio.client.MarketNewsRssClient.NewsHeadline;
import com.myhome.backend.domain.portfolio.client.MarketNewsRssClient.StockNewsQuery;
import com.myhome.backend.domain.portfolio.client.TossInvestClient;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.AiReportDetailResponse;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.AiReportPageResponse;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.AiReportSummaryResponse;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.BriefingSource;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.MarketSpotlight;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.OpinionResult;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.RiskAlert;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.StructuredReportContent;
import com.myhome.backend.domain.portfolio.dto.AiReportDtos.WatchlistSignal;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.AccountSummary;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.DashboardResponse;
import com.myhome.backend.domain.portfolio.dto.DashboardDtos.Holding;
import com.myhome.backend.domain.portfolio.dto.InsightDtos.InstrumentInsightResponse;
import com.myhome.backend.domain.portfolio.dto.MarketRadarDtos.MarketRadarResponse;
import com.myhome.backend.domain.portfolio.dto.MarketRadarDtos.RadarQuoteItem;
import com.myhome.backend.domain.portfolio.dto.MarketRadarDtos.WatchlistItem;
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
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Supplier;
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
	private static final Duration DEFAULT_SCHEDULED_RETRY_DELAY = Duration.ofMinutes(10);

	private final InstrumentInsightService insightService;
	private final MarketRadarService marketRadarService;
	private final OpinionReviewer opinionReviewer;
	private final GeminiReportClient geminiClient;
	private final KisClient kisClient;
	private final TossInvestClient tossClient;
	private final MarketNewsRssClient newsRssClient;
	private final DiscordNotificationSender discordSender;
	private final IntegrationStatus integrationStatus;
	private final TransactionTemplate txTemplate;
	private final Clock clock;
	private final boolean asyncExecution;
	private final Duration scheduledRetryDelay;
	private final AtomicBoolean generating = new AtomicBoolean(false);
	private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
		Thread thread = new Thread(runnable, "portfolio-ai-report");
		thread.setDaemon(true);
		return thread;
	});
	private final ScheduledExecutorService retryScheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
		Thread thread = new Thread(runnable, "portfolio-ai-report-retry");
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
			MarketRadarService marketRadarService,
			OpinionReviewer opinionReviewer,
			GeminiReportClient geminiClient,
			KisClient kisClient,
			TossInvestClient tossClient,
			MarketNewsRssClient newsRssClient,
			DiscordNotificationSender discordSender,
			IntegrationStatus integrationStatus,
			PlatformTransactionManager transactionManager
	) {
		this(reportRepository, profileRepository, instrumentRepository, dashboardService, insightService, marketRadarService, opinionReviewer,
				geminiClient, kisClient, tossClient, newsRssClient, discordSender,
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
		this(reportRepository, profileRepository, instrumentRepository, dashboardService, insightService, null, null,
				geminiClient, kisClient, tossClient, newsRssClient, discordSender,
				integrationStatus, txTemplate, clock, asyncExecution);
	}

	AiReportServiceImpl(
			AiReportRepository reportRepository,
			InvestorProfileRepository profileRepository,
			InstrumentRepository instrumentRepository,
			DashboardService dashboardService,
			InstrumentInsightService insightService,
			MarketRadarService marketRadarService,
			OpinionReviewer opinionReviewer,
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
		this(reportRepository, profileRepository, instrumentRepository, dashboardService, insightService, marketRadarService, opinionReviewer,
				geminiClient, kisClient, tossClient, newsRssClient, discordSender,
				integrationStatus, txTemplate, clock, asyncExecution, DEFAULT_SCHEDULED_RETRY_DELAY);
	}

	AiReportServiceImpl(
			AiReportRepository reportRepository,
			InvestorProfileRepository profileRepository,
			InstrumentRepository instrumentRepository,
			DashboardService dashboardService,
			InstrumentInsightService insightService,
			MarketRadarService marketRadarService,
			OpinionReviewer opinionReviewer,
			GeminiReportClient geminiClient,
			KisClient kisClient,
			TossInvestClient tossClient,
			MarketNewsRssClient newsRssClient,
			DiscordNotificationSender discordSender,
			IntegrationStatus integrationStatus,
			TransactionTemplate txTemplate,
			Clock clock,
			boolean asyncExecution,
			Duration scheduledRetryDelay
	) {
		this.reportRepository = reportRepository;
		this.profileRepository = profileRepository;
		this.instrumentRepository = instrumentRepository;
		this.dashboardService = dashboardService;
		this.insightService = insightService;
		this.marketRadarService = marketRadarService;
		this.opinionReviewer = opinionReviewer;
		this.geminiClient = geminiClient;
		this.kisClient = kisClient;
		this.tossClient = tossClient;
		this.newsRssClient = newsRssClient;
		this.discordSender = discordSender;
		this.integrationStatus = integrationStatus;
		this.txTemplate = txTemplate;
		this.clock = clock;
		this.asyncExecution = asyncExecution;
		this.scheduledRetryDelay = scheduledRetryDelay == null ? DEFAULT_SCHEDULED_RETRY_DELAY : scheduledRetryDelay;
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
		retryScheduler.shutdownNow();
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
				completeReport(reportId, effectiveType, notifyDiscord, false, false, 1);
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
		LocalDate usSession = LocalDate.ofInstant(clock.instant(), SEOUL).minusDays(1);
		while (PortfolioMarketCalendar.isWeekend(usSession)) {
			usSession = usSession.minusDays(1);
		}
		if (PortfolioMarketCalendar.isHoliday(Market.NASDAQ, usSession)) {
			log.info("Skipping morning brief: the US market was closed on {}.", usSession);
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
		runScheduledAttempt(type, requirePortfolio, 1);
	}

	private void runScheduledAttempt(ReportType type, boolean requirePortfolio, int attempt) {
		DashboardResponse dashboard = dashboardService.getDashboard("3M");
		if (requirePortfolio && dashboard.accounts().isEmpty() && dashboard.holdings().isEmpty()) {
			log.info("Skipping scheduled {} report: portfolio has no accounts or holdings.", type);
			return;
		}
		if (!generating.compareAndSet(false, true)) {
			log.info("Skipping scheduled {} report (attempt {}): generation already in progress.", type, attempt);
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
			boolean failedFirstAttempt = false;
			try {
				log.info("Starting scheduled {} report generation (reportId={}, attempt={}).", type, reportId, attempt);
				failedFirstAttempt = !completeReport(reportId, type, true, true, requirePortfolio, attempt);
			} finally {
				generating.set(false);
			}
			if (failedFirstAttempt && attempt == 1) {
				scheduleDelayedRetry(type, requirePortfolio);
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

	private void scheduleDelayedRetry(ReportType type, boolean requirePortfolio) {
		long delayMillis = Math.max(0L, scheduledRetryDelay.toMillis());
		log.info("Scheduling 1 automatic retry for {} in {} ms.", type, delayMillis);
		Runnable retryTask = () -> {
			try {
				LocalDate today = LocalDate.ofInstant(clock.instant(), SEOUL);
				Boolean alreadyReady = txTemplate.execute(status ->
						reportRepository.existsByReportTypeAndReportDateAndStatus(type, today, ReportStatus.READY));
				if (Boolean.TRUE.equals(alreadyReady)) {
					log.info("Skipping delayed retry for {}: a READY report for {} already exists.", type, today);
					return;
				}
				runScheduledAttempt(type, requirePortfolio, 2);
			} catch (RuntimeException exception) {
				log.warn("Delayed retry for {} failed unexpectedly: {}", type, exception.getMessage());
			}
		};
		if (!asyncExecution && delayMillis == 0L) {
			retryTask.run();
			return;
		}
		retryScheduler.schedule(retryTask, delayMillis, TimeUnit.MILLISECONDS);
	}

	private boolean completeReport(
			Long reportId, ReportType reportType, boolean notifyDiscord, boolean scheduled, boolean requirePortfolio, int attempt) {
		try {
			SnapshotPayload snapshot = reportType == ReportType.MORNING_BRIEF
					? buildMorningCommuteSnapshot()
					: buildAnonymizedPortfolioSnapshot(reportType);
			numberHeadlines(snapshot.payload());
			String inputJson = JSON.writeValueAsString(reportType == ReportType.MORNING_BRIEF && geminiClient.hasFreeKey()
					? withoutPersonalFigures(snapshot.payload())
					: snapshot.payload());
			log.info("Requesting Gemini for {} report #{} (scheduled={}, attempt={}).", reportType, reportId, scheduled, attempt);
			GeneratedReport generated = geminiClient.generateReportWithMeta(reportType, inputJson);
			StructuredReportContent content = ReportFactChecker.check(
					generated.content(), JSON.readValue(inputJson, MAP_TYPE), snapshot.opinionResults());
			if (content.removedCount() > 0) {
				log.info("Report #{}: dropped {} statements the input does not support.", reportId, content.removedCount());
			}
			String contentJson = JSON.writeValueAsString(content);
			Instant completedAt = clock.instant();

			txTemplate.executeWithoutResult(status -> reportRepository.findById(reportId).ifPresent(entity ->
					entity.complete(generated.modelUsed(), snapshot.dataSource(), content.headline(), contentJson, inputJson, completedAt)));

			if (notifyDiscord && discordSender.isConfigured()) {
				sendCoachBriefingToDiscord(reportId, reportType, snapshot, content);
			}
			log.info("Completed {} report #{} (model={}, discord={}, attempt={}).",
					reportType, reportId, generated.modelUsed(), notifyDiscord, attempt);
			return true;
		} catch (RuntimeException exception) {
			log.warn("AI report #{} ({}, attempt={}) generation failed: {}", reportId, reportType, attempt, exception.getMessage());
			Instant completedAt = clock.instant();
			txTemplate.executeWithoutResult(status -> reportRepository.findById(reportId).ifPresent(entity ->
					entity.fail(exception.getMessage(), completedAt)));
			// On a scheduled briefing's first failure, defer Discord failure alert until the 10-minute retry also fails.
			if (scheduled && attempt >= 2 && notifyDiscord && discordSender.isConfigured()) {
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
						"10분 지연 재시도 및 대체 모델 전환 후에도 생성하지 못했습니다.\n원인: " + reason,
						DiscordNotificationSender.COLOR_WARNING_AMBER,
						List.of()), false);
			}
			return false;
		}
	}

	SnapshotPayload buildMorningCommuteSnapshot() {
		DashboardResponse dashboard = dashboardService.getDashboard("1M");
		Instant now = clock.instant();
		LocalDate today = LocalDate.ofInstant(now, SEOUL);
		BriefingMemory memory = loadRecentBriefingMemory(ReportType.MORNING_BRIEF, now);

		MarketRadarResponse radar = loadRadarSafely();

		List<Map<String, Object>> benchmarks = new ArrayList<>();
		List<String> benchmarkLines = new ArrayList<>();
		if (radar != null && !radar.usBenchmarks().isEmpty()) {
			for (RadarQuoteItem item : radar.usBenchmarks()) {
				if (item.price() == null) {
					continue;
				}
				Map<String, Object> row = new LinkedHashMap<>();
				row.put("symbol", item.symbol());
				row.put("label", item.name());
				boolean isIndexPoint = "PT".equals(item.tradingCurrency());
				row.put(isIndexPoint ? "indexPoint" : "closeUsd", item.price());
				row.put("dailyChangePct", item.dailyChangePct());
				benchmarks.add(row);
				String pct = item.dailyChangePct() == null ? ""
						: " (%s%s%%)".formatted(item.dailyChangePct().signum() > 0 ? "+" : "", item.dailyChangePct().toPlainString());
				String unit = isIndexPoint ? "" : "달러";
				benchmarkLines.add("• %s: %s%s%s".formatted(item.name(), item.price().stripTrailingZeros().toPlainString(), unit, pct));
			}
		} else if (kisClient != null && kisClient.isConfigured()) {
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

		List<String> keywordNames = new ArrayList<>(dashboard.holdings().stream().map(Holding::name).distinct().toList());
		if (radar != null) {
			radar.watchlist().stream().map(WatchlistItem::name).forEach(keywordNames::add);
		}
		List<NewsHeadline> rawHeadlines = new ArrayList<>();
		if (newsRssClient != null) {
			rawHeadlines.addAll(newsRssClient.fetchUsMarketHeadlines(keywordNames));
			List<StockNewsQuery> usQueries = buildStockNewsQueries(dashboard, radar, false);
			if (!usQueries.isEmpty()) {
				rawHeadlines.addAll(newsRssClient.fetchStockSpecificHeadlines(usQueries, 2, 6));
			}
		}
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
		if (radar != null) {
			if (!radar.usSectorLeaders().isEmpty()) {
				root.put("usSectorLeaders", toRadarMaps(radar.usSectorLeaders()));
			}
			if (!radar.usTopTraded().isEmpty()) {
				root.put("usTopTraded", toRadarMaps(radar.usTopTraded()));
			}
			List<Map<String, Object>> usBearish = extractBearishMovers(radar.usSectorLeaders(), radar.usTopTraded());
			if (!usBearish.isEmpty()) {
				root.put("bearishMovers", usBearish);
			}
			List<Map<String, Object>> watchlistMaps = toWatchlistMaps(radar.watchlist());
			if (!watchlistMaps.isEmpty()) {
				root.put("myWatchlist", watchlistMaps);
			}
		}
		root.put("fxRates", dashboard.freshness().fxRates());
		if (kisClient != null && kisClient.isConfigured()) {
			try {
				KisQuote liveFx = kisClient.fetchWonPerDollar();
				if (liveFx != null && liveFx.price() != null) {
					Map<String, Object> liveUsdKrw = new LinkedHashMap<>();
					liveUsdKrw.put("pair", "USD/KRW");
					liveUsdKrw.put("rate", liveFx.price());
					if (liveFx.dailyChangePct() != null) {
						liveUsdKrw.put("dailyChangePct", liveFx.dailyChangePct());
					}
					liveUsdKrw.put("source", "KIS 실시간 참고");
					root.put("liveUsdKrw", liveUsdKrw);
					NumberFormat nf = NumberFormat.getInstance(Locale.KOREA);
					String pct = liveFx.dailyChangePct() == null ? ""
							: " (%s%s%%)".formatted(liveFx.dailyChangePct().signum() > 0 ? "+" : "", liveFx.dailyChangePct().toPlainString());
					benchmarkLines.add("• 원달러 환율(실시간): %s원%s".formatted(
							nf.format(liveFx.price().setScale(0, RoundingMode.HALF_UP)), pct));
				}
			} catch (RuntimeException exception) {
				log.debug("Skipping live USD/KRW reference quote: {}", exception.getMessage());
			}
		}
		root.put("brandNewHeadlines", newsResult.brandNew().stream()
				.limit(14)
				.map(AiReportServiceImpl::toHeadlineMap)
				.toList());
		if (!newsResult.ongoingFollowUps().isEmpty()) {
			root.put("ongoingFollowUpHeadlines", newsResult.ongoingFollowUps().stream()
					.limit(3)
					.map(AiReportServiceImpl::toHeadlineMap)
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
				benchmarkLines,
				List.of());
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

		MarketRadarResponse radar = loadRadarSafely();

		List<Map<String, Object>> krBenchmarks = new ArrayList<>();
		List<String> krBenchmarkLines = new ArrayList<>();
		if (reportType != ReportType.WEEKLY) {
			NumberFormat nf = NumberFormat.getInstance(Locale.KOREA);
			if (radar != null && !radar.krBenchmarks().isEmpty()) {
				for (RadarQuoteItem item : radar.krBenchmarks()) {
					if (item.price() == null) {
						continue;
					}
					Map<String, Object> row = new LinkedHashMap<>();
					row.put("symbol", item.symbol());
					row.put("label", item.name());
					boolean isIndexPoint = "PT".equals(item.tradingCurrency());
					row.put(isIndexPoint ? "indexPoint" : "closeKrw", item.price());
					row.put("dailyChangePct", item.dailyChangePct());
					krBenchmarks.add(row);
					String pct = item.dailyChangePct() == null ? ""
							: " (%s%s%%)".formatted(item.dailyChangePct().signum() > 0 ? "+" : "", item.dailyChangePct().toPlainString());
					String unit = isIndexPoint ? "" : "원";
					krBenchmarkLines.add("• %s: %s%s%s".formatted(item.name(), nf.format(item.price()), unit, pct));
				}
			} else if (kisClient != null && kisClient.isConfigured()) {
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
		if (reportType == ReportType.ON_DEMAND && radar != null && !radar.usBenchmarks().isEmpty()) {
			root.put("usBenchmarks", toRadarMaps(radar.usBenchmarks()));
		}
		List<OpinionResult> opinionResults = List.of();
		if (reportType == ReportType.WEEKLY) {
			List<Map<String, Object>> weekly = loadWeeklyBenchmarks(today);
			if (!weekly.isEmpty()) {
				root.put("weeklyBenchmarks", weekly);
			}
			opinionResults = opinionReviewer == null ? List.of() : opinionReviewer.review(today);
			if (!opinionResults.isEmpty()) {
				root.put("opinionResults", opinionResults);
			}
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
		if (radar != null) {
			if (!radar.krSectorLeaders().isEmpty()) {
				root.put("krSectorLeaders", toRadarMaps(radar.krSectorLeaders()));
			}
			if (!radar.krTopTraded().isEmpty()) {
				root.put("krTopTraded", toRadarMaps(radar.krTopTraded()));
			}
			if (reportType == ReportType.WEEKLY || reportType == ReportType.ON_DEMAND) {
				if (!radar.usSectorLeaders().isEmpty()) {
					root.put("usSectorLeaders", toRadarMaps(radar.usSectorLeaders()));
				}
				if (!radar.usTopTraded().isEmpty()) {
					root.put("usTopTraded", toRadarMaps(radar.usTopTraded()));
				}
			}
			List<Map<String, Object>> krBearish = extractBearishMovers(radar.krSectorLeaders(), radar.krTopTraded());
			if (!krBearish.isEmpty()) {
				root.put("bearishMovers", krBearish);
			}
			List<Map<String, Object>> watchlistMaps = toWatchlistMaps(radar.watchlist());
			if (!watchlistMaps.isEmpty()) {
				root.put("myWatchlist", watchlistMaps);
			}
		}
		if (newsRssClient != null) {
			List<String> keywordNames = new ArrayList<>(dashboard.holdings().stream().map(Holding::name).distinct().toList());
			if (radar != null) {
				radar.watchlist().stream().map(WatchlistItem::name).forEach(keywordNames::add);
			}
			List<NewsHeadline> rawKr = new ArrayList<>(newsRssClient.fetchKrMarketHeadlines(keywordNames));
			List<StockNewsQuery> krQueries = buildStockNewsQueries(dashboard, radar, true);
			if (!krQueries.isEmpty()) {
				rawKr.addAll(newsRssClient.fetchStockSpecificHeadlines(krQueries, 2, 6));
			}
			// Only the daily brief hides topics it already covered; the other two are read on their own.
			ClassifiedNews krNewsResult = classifyFreshVsOngoingHeadlines(rawKr,
					reportType == ReportType.DAILY_BRIEF ? memory.priorTopicSignatures() : List.of());
			if (reportType != ReportType.DAILY_BRIEF) {
				List<NewsHeadline> rawUs = new ArrayList<>(newsRssClient.fetchUsMarketHeadlines(keywordNames));
				List<StockNewsQuery> usQueries = buildStockNewsQueries(dashboard, radar, false);
				if (!usQueries.isEmpty()) {
					rawUs.addAll(newsRssClient.fetchStockSpecificHeadlines(usQueries, 2, 4));
				}
				List<Map<String, Object>> usNews = classifyFreshVsOngoingHeadlines(rawUs, List.of()).brandNew().stream()
						.limit(10)
						.map(AiReportServiceImpl::toHeadlineMap)
						.toList();
				if (!usNews.isEmpty()) {
					root.put("brandNewHeadlines", usNews);
				}
			}
			if (reportType == ReportType.WEEKLY) {
				List<Map<String, Object>> weekNews = loadWeeklyHeadlines(today);
				if (!weekNews.isEmpty()) {
					root.put("weeklyHeadlines", weekNews);
				}
			}
			if (!krNewsResult.brandNew().isEmpty()) {
				root.put("brandNewKrHeadlines", krNewsResult.brandNew().stream()
						.limit(12)
						.map(AiReportServiceImpl::toHeadlineMap)
						.toList());
			}
			if (!krNewsResult.ongoingFollowUps().isEmpty()) {
				root.put("ongoingFollowUpHeadlines", krNewsResult.ongoingFollowUps().stream()
						.limit(3)
						.map(AiReportServiceImpl::toHeadlineMap)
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
				krBenchmarkLines,
				opinionResults);
	}

	/** RSS feeds only hold the latest items, so the week is rebuilt from the headlines the weekday reports stored. */
	private List<Map<String, Object>> loadWeeklyHeadlines(LocalDate today) {
		List<Map<String, Object>> collected = new ArrayList<>();
		List<TopicSignature> seen = new ArrayList<>();
		for (AiReport report : reportRepository.findByStatusAndReportDateGreaterThanEqualOrderByCreatedAtAsc(
				ReportStatus.READY, today.minusDays(6))) {
			if (report.getReportType() == ReportType.WEEKLY || !StringUtils.hasText(report.getInputSnapshotJson())) {
				continue;
			}
			Map<String, Object> input = JSON.readValue(report.getInputSnapshotJson(), MAP_TYPE);
			for (String key : List.of("brandNewHeadlines", "brandNewKrHeadlines")) {
				int taken = 0;
				for (Object entry : input.get(key) instanceof List<?> list ? list : List.of()) {
					if (taken >= 3 || !(entry instanceof Map<?, ?> headline) || headline.get("title") == null) {
						continue;
					}
					TopicSignature signature = signatureOf(headline.get("title") + " "
							+ (headline.get("summary") == null ? "" : headline.get("summary")));
					if (seen.stream().anyMatch(prior -> isSimilarTopic(signature, prior))) {
						continue;
					}
					seen.add(signature);
					Map<String, Object> copy = new LinkedHashMap<>();
					headline.forEach((field, value) -> copy.put(String.valueOf(field), value));
					copy.put("reportDate", report.getReportDate().toString());
					collected.add(copy);
					taken++;
				}
			}
		}
		return collected;
	}

	private List<Map<String, Object>> loadWeeklyBenchmarks(LocalDate today) {
		if (kisClient == null || !kisClient.isConfigured()) {
			return List.of();
		}
		List<Map<String, Object>> rows = new ArrayList<>();
		LocalDate from = today.minusDays(16);
		for (KrBenchmarkSpec spec : KR_BENCHMARKS) {
			addWeeklyChange(rows, spec.symbol(), spec.label(), () -> kisClient.fetchDomesticDailyPrices(spec.symbol(), from, today));
		}
		for (UsBenchmarkSpec spec : US_BENCHMARKS) {
			addWeeklyChange(rows, spec.symbol(), spec.label(),
					() -> kisClient.fetchOverseasDailyPrices(spec.market(), spec.symbol(), from, today));
		}
		return rows;
	}

	private void addWeeklyChange(
			List<Map<String, Object>> rows, String symbol, String label, Supplier<List<KisDailyPrice>> fetch) {
		try {
			TreeMap<LocalDate, BigDecimal> closes = new TreeMap<>();
			fetch.get().forEach(price -> closes.put(price.date(), price.closePrice()));
			Map.Entry<LocalDate, BigDecimal> base = closes.isEmpty() ? null : closes.floorEntry(closes.lastKey().minusDays(7));
			if (base != null && base.getValue().signum() > 0) {
				Map<String, Object> row = new LinkedHashMap<>();
				row.put("symbol", symbol);
				row.put("name", label);
				row.put("fromDate", base.getKey().toString());
				row.put("toDate", closes.lastKey().toString());
				row.put("weeklyChangePct", OpinionReviewer.changePct(base.getValue(), closes.lastEntry().getValue()));
				rows.add(row);
			}
		} catch (RuntimeException exception) {
			log.debug("Skipping weekly change of {}: {}", symbol, exception.getMessage());
		}
		pauseQuietly(350L);
	}

	/**
	 * Builds up to 6 prioritized stock-specific Google News queries:
	 * up to 3 top non-held movers (by absolute daily move from top-traded / sector leaders) so market spotlights
	 * get real news reasons, plus up to 3 holdings/watchlist stocks for that market.
	 */
	static List<StockNewsQuery> buildStockNewsQueries(
			DashboardResponse dashboard, MarketRadarResponse radar, boolean domestic) {
		List<StockNewsQuery> queries = new ArrayList<>();
		Set<String> seenSymbols = new LinkedHashSet<>();

		if (radar != null) {
			List<RadarQuoteItem> moverPool = new ArrayList<>();
			moverPool.addAll(domestic ? radar.krTopTraded() : radar.usTopTraded());
			moverPool.addAll(domestic ? radar.krSectorLeaders() : radar.usSectorLeaders());
			moverPool.stream()
					.filter(item -> !item.held())
					.sorted(Comparator.comparing(
							(RadarQuoteItem i) -> i.dailyChangePct() == null ? BigDecimal.ZERO : i.dailyChangePct().abs(),
							Comparator.reverseOrder()))
					.forEach(item -> {
						if (queries.size() < 3 && seenSymbols.add(item.symbol().toUpperCase(Locale.ROOT))) {
							queries.add(new StockNewsQuery(item.symbol(), item.name(), domestic));
						}
					});
		}

		if (dashboard != null && dashboard.holdings() != null) {
			dashboard.holdings().stream()
					.filter(h -> domestic ? h.market() == Market.KRX : h.market() != Market.KRX)
					.sorted(Comparator.comparing(
							(Holding h) -> h.weightPercent() == null ? BigDecimal.ZERO : h.weightPercent(),
							Comparator.reverseOrder()))
					.forEach(h -> {
						if (queries.size() < 6 && seenSymbols.add(h.symbol().toUpperCase(Locale.ROOT))) {
							queries.add(new StockNewsQuery(h.symbol(), h.name(), domestic));
						}
					});
		}

		if (radar != null && radar.watchlist() != null) {
			for (WatchlistItem w : radar.watchlist()) {
				boolean matchMarket = domestic ? w.market() == Market.KRX : w.market() != Market.KRX;
				if (matchMarket && queries.size() < 6 && seenSymbols.add(w.symbol().toUpperCase(Locale.ROOT))) {
					queries.add(new StockNewsQuery(w.symbol(), w.name(), domestic));
				}
			}
		}
		return queries;
	}

	/** Short ids the AI cites as evidence and the server turns back into links. */
	private static void numberHeadlines(Map<String, Object> payload) {
		int next = 1;
		for (String key : ReportFactChecker.HEADLINE_KEYS) {
			for (Object row : payload.get(key) instanceof List<?> list ? list : List.of()) {
				@SuppressWarnings("unchecked")
				Map<String, Object> headline = (Map<String, Object>) row;
				headline.put("id", "N" + next++);
			}
		}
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
						if (parsed.marketSpotlights() != null && !parsed.marketSpotlights().isEmpty()) {
							item.put("coveredSpotlights", parsed.marketSpotlights().stream()
									.map(s -> s.name() + "(" + s.symbol() + ")")
									.limit(4)
									.toList());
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
		if (type == ReportType.MORNING_BRIEF || type == ReportType.DAILY_BRIEF) {
			sendMarketBriefingMessages(reportId, type, snapshot.reportDate(), content);
			return;
		}
		boolean weekly = type == ReportType.WEEKLY;
		EventType eventType = weekly ? EventType.WEEKLY_REPORT : EventType.ON_DEMAND_REPORT;
		String prefix = weekly ? "☕ [주말 전략 편지] " : "🧑‍💼 [종합 투자 코치] ";
		int color = DiscordNotificationSender.COLOR_REPORT_EMERALD;
		List<EmbedField> fields = new ArrayList<>();
		if (snapshot.netWorthKrw() != null) {
			NumberFormat nf = NumberFormat.getInstance(Locale.KOREA);
			String nw = "₩" + nf.format(snapshot.netWorthKrw());
			if (snapshot.dayNetWorthChange() != null) {
				String sign = snapshot.dayNetWorthChange().signum() > 0 ? "+" : "";
				nw += " (전일 대비 %s₩%s)".formatted(sign, nf.format(snapshot.dayNetWorthChange()));
			}
			fields.add(new EmbedField("💰 내 현재 순자산", nw, false));
		}
		appendBullAndBearNewsFields(fields, content.riskAlerts(), false);
		appendSpotlightAndWatchlistFields(fields, content);
		if (StringUtils.hasText(content.ongoingContextSummary())) {
			fields.add(new EmbedField("📌 이미 알고 있는 기존 흐름 정리", truncateField(content.ongoingContextSummary()), false));
		}
		appendHoldingField(fields, content);
		if (!content.opinionResults().isEmpty()) {
			fields.add(new EmbedField("🔎 지난 의견은 맞았을까", content.opinionResults().stream()
					.map(r -> "• %s 의견 %d주 뒤: %d건 중 %d건 맞음, 평균 %s%s%%".formatted(
							r.positive() ? "긍정" : "주의", r.weeks(), r.count(), r.matched(),
							r.averageChangePct().signum() > 0 ? "+" : "", r.averageChangePct().toPlainString()))
					.collect(Collectors.joining("\n")), false));
		}
		appendActionField(fields, content);

		if (StringUtils.hasText(content.finalEasySummary())) {
			fields.add(new EmbedField("📝 마지막 핵심 정리 (쉬운 3줄 요약)", truncateField(content.finalEasySummary()), false));
		}

		discordSender.send(new DiscordEmbedMessage(
				eventType,
				null,
				reportId,
				prefix + snapshot.reportDate() + " — " + content.headline(),
				content.overallSummary(),
				color,
				fields), !weekly);
	}

	private void sendMarketBriefingMessages(Long reportId, ReportType type, LocalDate date, StructuredReportContent content) {
		boolean us = type == ReportType.MORNING_BRIEF;
		EventType eventType = us ? EventType.MORNING_BRIEF : EventType.DAILY_BRIEF;
		String market = us ? "미장" : "국장";
		sendMarketBriefingMessage(reportId, eventType, market, date, content, false);
		sendMarketBriefingMessage(reportId, eventType, market, date, content, true);
		sendMyAccountMessage(reportId, eventType, market, date, content);
	}

	private void sendMyAccountMessage(
			Long reportId, EventType type, String market, LocalDate date, StructuredReportContent content) {
		List<EmbedField> fields = new ArrayList<>();
		appendHoldingField(fields, content);
		appendWatchlistField(fields, content);
		appendActionField(fields, content);
		if (fields.isEmpty() && !StringUtils.hasText(content.finalEasySummary())) {
			return;
		}
		try {
			discordSender.send(new DiscordEmbedMessage(type, null, reportId,
					"[%s · 내 계좌] %s".formatted(market, date), content.finalEasySummary(),
					DiscordNotificationSender.COLOR_REPORT_EMERALD, fields), false);
		} catch (RuntimeException exception) {
			log.warn("Discord briefing #{} account delivery failed ({}).", reportId, exception.getClass().getSimpleName());
		}
	}

	/** First source only: Discord fields are short, and the report page lists them all. */
	private static String sourceLine(List<BriefingSource> sources) {
		if (sources == null || sources.isEmpty()) {
			return "";
		}
		BriefingSource source = sources.get(0);
		String title = source.title().replace('[', '(').replace(']', ')');
		return "\n근거: " + source.publisher() + " · "
				+ (source.url() == null ? title : "[" + title + "](" + source.url().replace(")", "%29") + ")");
	}

	/** Shortens the text rather than the source line, so a link is never cut in half. */
	private static String withSource(String text, List<BriefingSource> sources) {
		String line = sourceLine(sources);
		if (line.length() > 700) {
			return truncateField(text);
		}
		int room = 980 - line.length();
		return (text.length() <= room ? text : text.substring(0, room - 1) + "…") + line;
	}

	private void sendMarketBriefingMessage(Long reportId, EventType type, String market, LocalDate date,
			StructuredReportContent content, boolean bearish) {
		String direction = bearish ? "악재" : "호재";
		List<EmbedField> fields = new ArrayList<>();
		for (RiskAlert item : content.riskAlerts()) {
			if (item != null && isBearishAlert(item) == bearish) {
				fields.add(new EmbedField(item.title(), withSource(item.detail(), item.sources()), false));
			}
		}
		for (MarketSpotlight item : content.marketSpotlights()) {
			String sentiment = item == null || item.sentiment() == null ? "" : item.sentiment().trim();
			if (!(bearish ? "BEARISH" : "BULLISH").equalsIgnoreCase(sentiment) || !StringUtils.hasText(item.whyHot())) {
				continue;
			}
			String change = StringUtils.hasText(item.changeSummary()) ? " · " + item.changeSummary() : "";
			String relation = StringUtils.hasText(item.relationToMe()) ? "\n" + item.relationToMe() : "";
			fields.add(new EmbedField(item.name() + change, withSource(item.whyHot() + relation, item.sources()), false));
		}
		try {
			discordSender.send(new DiscordEmbedMessage(type, null, reportId,
					"[%s · %s] %s".formatted(market, direction, date),
					fields.isEmpty() ? "브리핑에서 확인된 " + direction + " 항목이 없습니다." : "국장·미장 종합 브리핑에서 정리한 " + direction + "입니다.",
					bearish ? DiscordNotificationSender.COLOR_LOSS_BLUE : DiscordNotificationSender.COLOR_GAIN_RED,
					fields), false);
		} catch (RuntimeException exception) {
			log.warn("Discord briefing #{} {} delivery failed ({}).", reportId, direction, exception.getClass().getSimpleName());
		}
	}

	private MarketRadarResponse loadRadarSafely() {
		if (marketRadarService == null) {
			return null;
		}
		try {
			return marketRadarService.getMarketRadar(false);
		} catch (RuntimeException exception) {
			log.debug("Skipping market radar enrichment for AI report: {}", exception.getMessage());
			return null;
		}
	}

	private static Map<String, Object> toHeadlineMap(NewsHeadline n) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("source", n.source());
		map.put("title", n.title());
		map.put("summary", n.summary());
		if (n.url() != null) {
			map.put("url", n.url());
		}
		if (n.publishedAt() != null) {
			map.put("publishedAt", n.publishedAt().toString());
		}
		map.put("toneHint", MarketNewsRssClient.isBearishHeadline(n) ? "BEARISH_OR_RISK" : "GENERAL_OR_BULLISH");
		return map;
	}

	private static List<Map<String, Object>> toRadarMaps(List<RadarQuoteItem> items) {
		return items.stream()
				.filter(i -> !i.held())
				.map(i -> {
					Map<String, Object> m = new LinkedHashMap<>();
					m.put("symbol", i.symbol());
					m.put("name", i.name());
					m.put("sector", i.sector());
					m.put("currency", i.tradingCurrency());
					m.put("price", i.price());
					if (i.dailyChangePct() != null) {
						m.put("dailyChangePct", i.dailyChangePct());
					}
					if (i.tradingValue() != null) {
						m.put("tradingValue", i.tradingValue());
					}
					return m;
				})
				.toList();
	}

	private static List<Map<String, Object>> extractBearishMovers(
			List<RadarQuoteItem> sectors, List<RadarQuoteItem> topTraded) {
		Map<String, RadarQuoteItem> negatives = new LinkedHashMap<>();
		for (List<RadarQuoteItem> group : List.of(sectors, topTraded)) {
			for (RadarQuoteItem item : group) {
				if (item.dailyChangePct() != null && item.dailyChangePct().signum() < 0) {
					negatives.putIfAbsent(item.symbol(), item);
				}
			}
		}
		return negatives.values().stream()
				.sorted(Comparator.comparing(RadarQuoteItem::dailyChangePct))
				.limit(5)
				.map(i -> Map.<String, Object>of(
						"symbol", i.symbol(),
						"name", i.name(),
						"sector", i.sector(),
						"dailyChangePct", i.dailyChangePct()))
				.toList();
	}

	/** Google may use free-tier input to improve its products: keep names and market data, drop the owner's own figures and notes. */
	static Map<String, Object> withoutPersonalFigures(Map<String, Object> payload) {
		Map<String, Object> safe = new LinkedHashMap<>(payload);
		safe.remove("dcRiskSummary");
		safe.remove("investorProfile");
		safe.computeIfPresent("myHoldings", (key, rows) -> withoutFields(rows, "avgPriceLocal", "returnRatePct", "weightPct"));
		safe.computeIfPresent("myWatchlist", (key, rows) -> withoutFields(rows, "watchMemo"));
		// Other briefings are written from account figures, so only earlier morning ones may be quoted.
		safe.computeIfPresent("alreadyCoveredBriefings", (key, rows) -> withoutFields(((List<?>) rows).stream()
				.filter(row -> ReportType.MORNING_BRIEF.name().equals(((Map<?, ?>) row).get("reportType")))
				.toList(), "previousActions"));
		return safe;
	}

	private static List<Map<Object, Object>> withoutFields(Object rows, String... fields) {
		return ((List<?>) rows).stream().map(row -> {
			Map<Object, Object> copy = new LinkedHashMap<>((Map<?, ?>) row);
			copy.keySet().removeAll(List.of(fields));
			return copy;
		}).toList();
	}

	private static List<Map<String, Object>> toWatchlistMaps(List<WatchlistItem> items) {
		return items.stream()
				.filter(i -> !i.held())
				.map(i -> {
					Map<String, Object> m = new LinkedHashMap<>();
					m.put("symbol", i.symbol());
					m.put("name", i.name());
					m.put("market", i.market().name());
					m.put("currency", i.tradingCurrency());
					if (i.closePrice() != null) {
						m.put("closePrice", i.closePrice());
					}
					if (i.dailyChangePct() != null) {
						m.put("dailyChangePct", i.dailyChangePct());
					}
					if (StringUtils.hasText(i.watchMemo())) {
						m.put("watchMemo", i.watchMemo());
					}
					return m;
				})
				.toList();
	}

	private static void appendBullAndBearNewsFields(List<EmbedField> fields, List<RiskAlert> alerts, boolean usMarket) {
		if (alerts == null || alerts.isEmpty()) {
			return;
		}
		List<RiskAlert> bulls = new ArrayList<>();
		List<RiskAlert> bears = new ArrayList<>();
		for (RiskAlert item : alerts) {
			if (isBearishAlert(item)) {
				bears.add(item);
			} else {
				bulls.add(item);
			}
		}
		if (!bulls.isEmpty()) {
			StringBuilder sb = new StringBuilder();
			for (RiskAlert item : bulls) {
				sb.append("• **").append(item.title()).append("**: ").append(item.detail()).append("\n");
			}
			fields.add(new EmbedField(
					usMarket ? "📈 간밤 미국 호재 · 상승 동력" : "📈 오늘의 호재 · 상승 동력",
					truncateField(sb.toString().trim()),
					false));
		}
		if (!bears.isEmpty()) {
			StringBuilder sb = new StringBuilder();
			for (RiskAlert item : bears) {
				sb.append("• **").append(item.title()).append("**: ").append(item.detail()).append("\n");
			}
			fields.add(new EmbedField(
					usMarket ? "🚨 간밤 미국 악재 · 경계 리스크" : "🚨 오늘의 악재 · 경계 리스크",
					truncateField(sb.toString().trim()),
					false));
		}
	}

	private static void appendHoldingField(List<EmbedField> fields, StructuredReportContent content) {
		if (!content.holdingAnalyses().isEmpty()) {
			fields.add(new EmbedField("👀 내 보유 종목 진단", truncateField(content.holdingAnalyses().stream()
					.map(h -> "• **" + h.name() + "** (`" + h.stance() + "`): " + h.summary())
					.collect(Collectors.joining("\n"))), false));
		}
	}

	private static void appendActionField(List<EmbedField> fields, StructuredReportContent content) {
		if (!content.actionChecklist().isEmpty()) {
			fields.add(new EmbedField("🧭 코치의 추천 액션", truncateField(content.actionChecklist().stream()
					.map(item -> "• " + item)
					.collect(Collectors.joining("\n"))), false));
		}
	}

	private static void appendSpotlightAndWatchlistFields(List<EmbedField> fields, StructuredReportContent content) {
		if (content.marketSpotlights() != null && !content.marketSpotlights().isEmpty()) {
			StringBuilder sb = new StringBuilder();
			for (MarketSpotlight s : content.marketSpotlights()) {
				boolean bear = s.sentiment() != null && s.sentiment().toUpperCase(Locale.ROOT).contains("BEAR");
				String badge = bear ? "🚨[악재·주의]" : "📈[호재·강세]";
				sb.append("• ").append(badge).append(" **").append(s.name()).append("**");
				if (StringUtils.hasText(s.changeSummary())) {
					sb.append(" (").append(s.changeSummary()).append(")");
				}
				sb.append(": ").append(s.whyHot());
				if (StringUtils.hasText(s.relationToMe())) {
					sb.append(" → _").append(s.relationToMe()).append("_");
				}
				sb.append("\n");
			}
			fields.add(new EmbedField("🔥 비보유 시장 주목주 (호재·악재)", truncateField(sb.toString().trim()), false));
		}
		appendWatchlistField(fields, content);
	}

	private static void appendWatchlistField(List<EmbedField> fields, StructuredReportContent content) {
		if (content.watchlistSignals() != null && !content.watchlistSignals().isEmpty()) {
			StringBuilder sb = new StringBuilder();
			for (WatchlistSignal w : content.watchlistSignals()) {
				sb.append("• **").append(w.name()).append("** (`").append(w.stance()).append("`): ").append(w.summary());
				if (StringUtils.hasText(w.actionNote())) {
					sb.append(" · ").append(w.actionNote());
				}
				sb.append("\n");
			}
			fields.add(new EmbedField("👀 내 관심 종목 체크", truncateField(sb.toString().trim()), false));
		}
	}

	static boolean isBearishAlert(RiskAlert item) {
		if (item == null) {
			return false;
		}
		if (StringUtils.hasText(item.sentiment())) {
			String upper = item.sentiment().trim().toUpperCase(Locale.ROOT);
			if (upper.contains("BEAR") || upper.contains("악재") || upper.contains("NEGATIVE") || upper.contains("RISK")) {
				return true;
			}
			if (upper.contains("BULL") || upper.contains("호재") || upper.contains("POSITIVE")) {
				return false;
			}
		}
		if ("HIGH".equalsIgnoreCase(item.severity())) {
			return true;
		}
		return MarketNewsRssClient.isBearishHeadline(
				new NewsHeadline("", item.title() == null ? "" : item.title(), item.detail() == null ? "" : item.detail(), null));
	}

	private static String truncateField(String value) {
		if (value == null) {
			return "";
		}
		return value.length() <= 980 ? value : value.substring(0, 977) + "…";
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
			List<String> benchmarkLines,
			List<OpinionResult> opinionResults
	) {
	}
}
